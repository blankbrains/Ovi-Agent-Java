package com.oviagent.host.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.util.Json;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 与 Python {@code ovi_agent.agent.ModelClient} 对齐：OpenAI Chat / Responses / Anthropic Messages
 * 三种协议 + SSE 流式，把不同提供商响应统一为 {@link ModelReply}。
 */
public class ModelClient implements ModelInvoker {

    public interface DeltaSink {
        void accept(String delta);
    }

    public static class ModelReply {
        public String content;
        public String reasoning;
        public List<Map<String, Object>> toolCalls = new ArrayList<>();
        public Map<String, Object> usage = new LinkedHashMap<>();

        public ModelReply() {}

        public ModelReply(String content, String reasoning, List<Map<String, Object>> toolCalls, Map<String, Object> usage) {
            this.content = content;
            this.reasoning = reasoning;
            this.toolCalls = toolCalls == null ? new ArrayList<>() : toolCalls;
            this.usage = usage == null ? new LinkedHashMap<>() : usage;
        }
    }

    private static class HttpFailure extends RuntimeException {
        final int status;
        final String requestId;
        final String body;

        HttpFailure(int status, String requestId, String body) {
            super("HTTP " + status);
            this.status = status;
            this.requestId = requestId;
            this.body = body;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OviAgentProperties settings;
    private final Map<String, Object> config;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    public ModelClient(OviAgentProperties settings, Map<String, Object> config) {
        this.settings = settings;
        this.config = config == null ? new LinkedHashMap<>() : config;
    }

    public Map<String, Object> config() {
        return config;
    }

    public OviAgentProperties settings() {
        return settings;
    }

    public ModelReply complete(List<Map<String, Object>> messages) {
        return complete(messages, null, null, null, null);
    }

    public ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                               List<Map<String, Object>> baseTools) {
        return complete(messages, extraTools, baseTools, null, null);
    }

    public ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                               List<Map<String, Object>> baseTools, DeltaSink onTextDelta, DeltaSink onReasoningDelta) {
        boolean[] emitted = {false};
        // 只有尚未向界面发出流式内容时才重试，避免用户看到重复片段。
        RuntimeException last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                return completeOnce(messages, extraTools, baseTools,
                        onTextDelta == null ? null : d -> { emitted[0] = true; onTextDelta.accept(d); },
                        onReasoningDelta == null ? null : d -> { emitted[0] = true; onReasoningDelta.accept(d); });
            } catch (HttpFailure e) {
                last = e;
                boolean transientError = e.status == 429 || e.status >= 500;
                if (attempt >= 2 || emitted[0] || !transientError) {
                    throw new RuntimeException(modelError(e));
                }
                sleep(400L * (1L << attempt));
            } catch (IOException e) {
                last = new RuntimeException(e);
                if (attempt >= 2 || emitted[0]) {
                    throw new RuntimeException("Model provider request timed out".equals(e.getMessage())
                            ? e.getMessage() : "Model provider network error: " + e.getMessage());
                }
                sleep(400L * (1L << attempt));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Model provider request interrupted");
            }
        }
        throw new RuntimeException(last == null ? "model request failed" : modelError(last));
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private ModelReply completeOnce(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                    List<Map<String, Object>> baseTools, DeltaSink onTextDelta, DeltaSink onReasoningDelta)
            throws IOException, InterruptedException {
        String provider = str(config.get("provider"), settings.getProvider());
        if ("anthropic".equals(provider)) {
            return anthropic(messages, extraTools == null ? List.of() : extraTools, baseTools, onTextDelta, onReasoningDelta);
        }
        return openaiCompatible(messages, extraTools == null ? List.of() : extraTools, baseTools, onTextDelta, onReasoningDelta);
    }

    private String[] credentials() {
        String apiKey = str(config.get("api_key"), settings.getApiKey());
        if (apiKey.isEmpty()) apiKey = settings.getApiKey();
        String model = str(config.get("model"), settings.getModel());
        if (model.isEmpty()) model = settings.getModel();
        String baseUrl = str(config.get("base_url"), settings.getBaseUrl());
        if (baseUrl.isEmpty()) baseUrl = settings.getBaseUrl();
        baseUrl = baseUrl.replaceAll("/+$", "");
        return new String[]{apiKey, model, baseUrl};
    }

    private String str(Object value, String fallback) {
        if (value == null) return fallback == null ? "" : fallback;
        String s = String.valueOf(value);
        return s.isEmpty() ? (fallback == null ? "" : fallback) : s;
    }

    private static String randomId() {
        byte[] bytes = new byte[8];
        RANDOM.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(16);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ OpenAI Chat Completions

    private ModelReply openaiCompatible(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                        List<Map<String, Object>> baseTools, DeltaSink onTextDelta, DeltaSink onReasoningDelta)
            throws IOException, InterruptedException {
        String[] creds = credentials();
        String apiKey = creds[0], model = creds[1], baseUrl = creds[2];
        if (apiKey.isEmpty()) {
            return new ModelReply("模型尚未配置。请在“设置”中填写 API Key、模型和服务地址。", null, new ArrayList<>(),
                    emptyUsage());
        }
        if ("responses".equals(str(config.get("api_style"), ""))) {
            return responses(apiKey, model, baseUrl, messages, extraTools, baseTools, onTextDelta, onReasoningDelta);
        }
        List<Map<String, Object>> allTools = new ArrayList<>();
        allTools.addAll(baseTools == null ? AgentTools.TOOLS : baseTools);
        allTools.addAll(extraTools);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        if (!allTools.isEmpty()) {
            body.put("tools", allTools);
            body.put("tool_choice", "auto");
        }
        if (onTextDelta != null || onReasoningDelta != null) {
            return streamChat(apiKey, baseUrl, body, onTextDelta, onReasoningDelta);
        }
        JsonNode payload = postJson(baseUrl + "/chat/completions", apiKey, null, body);
        JsonNode message = payload.path("choices").path(0).path("message");
        List<Map<String, Object>> calls = new ArrayList<>();
        for (JsonNode item : message.path("tool_calls")) {
            Object arguments = parseArguments(item.path("function").path("arguments").asText("{}"));
            Map<String, Object> call = new LinkedHashMap<>();
            String id = item.path("id").asText("");
            call.put("id", id.isEmpty() ? randomId() : id);
            call.put("name", item.path("function").path("name").asText(""));
            call.put("arguments", arguments);
            calls.add(call);
        }
        JsonNode usage = payload.path("usage");
        return new ModelReply(
                message.has("content") && !message.get("content").isNull() ? message.get("content").asText() : null,
                message.has("reasoning_content") && !message.get("reasoning_content").isNull() ? message.get("reasoning_content").asText() : null,
                calls,
                modelUsage(usage.path("prompt_tokens").asInt(0), usage.path("completion_tokens").asInt(0),
                        usage.path("total_tokens").asInt(0), openaiCacheUsage(usage, "prompt_tokens_details")));
    }

    private ModelReply streamChat(String apiKey, String baseUrl, Map<String, Object> body,
                                  DeltaSink onTextDelta, DeltaSink onReasoningDelta) throws IOException, InterruptedException {
        Map<String, Object> requestBody = new LinkedHashMap<>(body);
        requestBody.put("stream", true);
        // Some OpenAI-compatible gateways (including older DashScope/Qwen deployments) reject
        // stream_options even though their SSE stream is valid.
        String provider = str(config.get("provider"), settings.getProvider()).toLowerCase(Locale.ROOT);
        if (!"qwen".equals(provider) && !baseUrl.toLowerCase(Locale.ROOT).contains("dashscope")) {
            Map<String, Object> streamOptions = new LinkedHashMap<>();
            streamOptions.put("include_usage", true);
            requestBody.put("stream_options", streamOptions);
        }
        List<String> textParts = new ArrayList<>();
        List<String> reasoningParts = new ArrayList<>();
        Map<Integer, Map<String, String>> toolParts = new TreeMap<>();
        JsonNode usage = null;
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(requestBody), StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) {
            throw httpFailure(response);
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String raw = line.substring(5).strip();
                if ("[DONE]".equals(raw)) break;
                JsonNode chunk;
                try {
                    chunk = Json.MAPPER.readTree(raw);
                } catch (Exception e) {
                    continue;
                }
                if (chunk.has("usage") && !chunk.get("usage").isNull() && chunk.get("usage").size() > 0) {
                    usage = chunk.get("usage");
                }
                JsonNode choices = chunk.path("choices");
                if (!choices.isArray() || choices.isEmpty()) continue;
                JsonNode delta = choices.get(0).path("delta");
                JsonNode content = delta.get("content");
                if (content != null && !content.isNull() && !content.asText().isEmpty()) {
                    String text = content.asText();
                    textParts.add(text);
                    if (onTextDelta != null) onTextDelta.accept(text);
                }
                JsonNode reasoning = delta.has("reasoning_content") && !delta.get("reasoning_content").isNull()
                        ? delta.get("reasoning_content") : delta.get("reasoning");
                if (reasoning != null && !reasoning.isNull() && !reasoning.asText().isEmpty()) {
                    String text = reasoning.asText();
                    reasoningParts.add(text);
                    if (onReasoningDelta != null) onReasoningDelta.accept(text);
                }
                for (JsonNode call : delta.path("tool_calls")) {
                    int index = call.path("index").asInt(0);
                    Map<String, String> part = toolParts.computeIfAbsent(index, k -> {
                        Map<String, String> m = new LinkedHashMap<>();
                        m.put("id", "");
                        m.put("name", "");
                        m.put("arguments", "");
                        return m;
                    });
                    part.put("id", part.get("id") + call.path("id").asText(""));
                    part.put("name", part.get("name") + call.path("function").path("name").asText(""));
                    part.put("arguments", part.get("arguments") + call.path("function").path("arguments").asText(""));
                }
            }
        }
        List<Map<String, Object>> calls = new ArrayList<>();
        for (Map<String, String> part : toolParts.values()) {
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", part.get("id").isEmpty() ? randomId() : part.get("id"));
            call.put("name", part.get("name"));
            call.put("arguments", parseArguments(part.get("arguments")));
            calls.add(call);
        }
        int inp = usage == null ? 0 : usage.path("prompt_tokens").asInt(0);
        int out = usage == null ? 0 : usage.path("completion_tokens").asInt(0);
        int total = usage != null && usage.has("total_tokens") ? usage.path("total_tokens").asInt(inp + out) : inp + out;
        return new ModelReply(joinOrNull(textParts), joinOrNull(reasoningParts), calls,
                modelUsage(inp, out, total, openaiCacheUsage(usage, "prompt_tokens_details")));
    }

    // ------------------------------------------------------------ OpenAI Responses

    private ModelReply responses(String apiKey, String model, String baseUrl, List<Map<String, Object>> messages,
                                 List<Map<String, Object>> extraTools, List<Map<String, Object>> baseTools,
                                 DeltaSink onTextDelta, DeltaSink onReasoningDelta) throws IOException, InterruptedException {
        List<Map<String, Object>> tools = new ArrayList<>();
        List<Map<String, Object>> all = new ArrayList<>(baseTools == null ? AgentTools.TOOLS : baseTools);
        all.addAll(extraTools);
        for (Map<String, Object> item : all) {
            Map<String, Object> fn = AgentTools.function(item);
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("type", "function");
            tool.put("name", fn.get("name"));
            tool.put("description", fn.get("description"));
            tool.put("parameters", fn.get("parameters"));
            tool.put("strict", false);
            tools.add(tool);
        }
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model);
        requestBody.put("input", messages);
        if (!tools.isEmpty()) requestBody.put("tools", tools);
        if (onTextDelta != null || onReasoningDelta != null) {
            return streamResponses(apiKey, baseUrl, requestBody, onTextDelta, onReasoningDelta);
        }
        JsonNode payload = postJson(baseUrl + "/responses", apiKey, null, requestBody);
        List<String> texts = new ArrayList<>();
        List<Map<String, Object>> calls = new ArrayList<>();
        for (JsonNode item : payload.path("output")) {
            String type = item.path("type").asText("");
            if ("message".equals(type)) {
                for (JsonNode part : item.path("content")) {
                    String pt = part.path("type").asText("");
                    if ("output_text".equals(pt) || "text".equals(pt)) texts.add(part.path("text").asText(""));
                }
            } else if ("function_call".equals(type)) {
                Map<String, Object> call = new LinkedHashMap<>();
                String id = item.path("call_id").asText("");
                if (id.isEmpty()) id = item.path("id").asText("");
                call.put("id", id.isEmpty() ? randomId() : id);
                call.put("name", item.path("name").asText(""));
                call.put("arguments", parseArguments(item.path("arguments").asText("{}")));
                calls.add(call);
            }
        }
        JsonNode usage = payload.path("usage");
        int inp = usage.path("input_tokens").asInt(0);
        int out = usage.path("output_tokens").asInt(0);
        int total = usage.has("total_tokens") ? usage.path("total_tokens").asInt(inp + out) : inp + out;
        return new ModelReply(texts.isEmpty() ? null : String.join("\n", texts), null, calls,
                modelUsage(inp, out, total, openaiCacheUsage(usage, "input_tokens_details")));
    }

    private ModelReply streamResponses(String apiKey, String baseUrl, Map<String, Object> body,
                                       DeltaSink onTextDelta, DeltaSink onReasoningDelta) throws IOException, InterruptedException {
        Map<String, Object> requestBody = new LinkedHashMap<>(body);
        requestBody.put("stream", true);
        List<String> textParts = new ArrayList<>();
        List<String> reasoningParts = new ArrayList<>();
        Map<String, Map<String, Object>> calls = new LinkedHashMap<>();
        JsonNode finalResponse = null;
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/responses"))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(requestBody), StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) throw httpFailure(response);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                String raw = line.substring(5).strip();
                if (raw.isEmpty() || "[DONE]".equals(raw)) continue;
                JsonNode event;
                try {
                    event = Json.MAPPER.readTree(raw);
                } catch (Exception e) {
                    continue;
                }
                String kind = event.path("type").asText("");
                if ("response.output_text.delta".equals(kind)) {
                    String delta = event.path("delta").asText("");
                    textParts.add(delta);
                    if (!delta.isEmpty() && onTextDelta != null) onTextDelta.accept(delta);
                } else if ("response.reasoning_summary_text.delta".equals(kind) || "response.reasoning_text.delta".equals(kind)) {
                    String delta = event.path("delta").asText("");
                    reasoningParts.add(delta);
                    if (!delta.isEmpty() && onReasoningDelta != null) onReasoningDelta.accept(delta);
                } else if ("response.output_item.added".equals(kind)) {
                    JsonNode item = event.path("item");
                    if ("function_call".equals(item.path("type").asText(""))) {
                        String key = item.path("call_id").asText("");
                        if (key.isEmpty()) key = item.path("id").asText("");
                        if (key.isEmpty()) key = randomId();
                        Map<String, Object> call = new LinkedHashMap<>();
                        call.put("id", key);
                        call.put("name", item.path("name").asText(""));
                        call.put("raw", item.path("arguments").asText(""));
                        calls.put(key, call);
                    }
                } else if ("response.function_call_arguments.delta".equals(kind)) {
                    String key = event.path("call_id").asText("");
                    if (key.isEmpty()) key = event.path("item_id").asText("");
                    Map<String, Object> call = calls.computeIfAbsent(key, k -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", k);
                        m.put("name", event.path("name").asText(""));
                        m.put("raw", "");
                        return m;
                    });
                    call.put("raw", String.valueOf(call.get("raw")) + event.path("delta").asText(""));
                } else if ("response.completed".equals(kind)) {
                    finalResponse = event.path("response");
                }
            }
        }
        JsonNode usage = finalResponse == null ? null : finalResponse.path("usage");
        List<Map<String, Object>> parsedCalls = new ArrayList<>();
        for (Map<String, Object> call : calls.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", call.get("id"));
            item.put("name", call.get("name"));
            item.put("arguments", parseArguments(String.valueOf(call.get("raw"))));
            parsedCalls.add(item);
        }
        int inp = usage == null ? 0 : usage.path("input_tokens").asInt(0);
        int out = usage == null ? 0 : usage.path("output_tokens").asInt(0);
        int total = usage != null && usage.has("total_tokens") ? usage.path("total_tokens").asInt(inp + out) : inp + out;
        return new ModelReply(joinOrNull(textParts), joinOrNull(reasoningParts), parsedCalls,
                modelUsage(inp, out, total, openaiCacheUsage(usage, "input_tokens_details")));
    }

    // ------------------------------------------------------------ Anthropic Messages

    private ModelReply anthropic(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                 List<Map<String, Object>> baseTools, DeltaSink onTextDelta, DeltaSink onReasoningDelta)
            throws IOException, InterruptedException {
        String[] creds = credentials();
        String apiKey = creds[0], model = creds[1], baseUrl = creds[2];
        if (apiKey.isEmpty()) {
            return new ModelReply("模型尚未配置。请在“设置”中填写 API Key。", null, new ArrayList<>(), emptyUsage());
        }
        String system = "You are Ovi-Agent, a careful local AI agent.";
        List<Map<String, Object>> clean = new ArrayList<>();
        for (Map<String, Object> message : messages) {
            String role = str(message.get("role"), "");
            if ("system".equals(role)) {
                Object content = message.get("content");
                if (content != null && !String.valueOf(content).isEmpty()) system = String.valueOf(content);
                continue;
            }
            if ("tool".equals(role)) {
                Map<String, Object> block = new LinkedHashMap<>();
                block.put("type", "tool_result");
                block.put("tool_use_id", message.get("tool_call_id"));
                block.put("content", message.get("content") == null ? "" : message.get("content"));
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", "user");
                item.put("content", List.of(block));
                clean.add(item);
                continue;
            }
            if ("assistant".equals(role) && message.get("tool_calls") instanceof List<?> toolCalls && !toolCalls.isEmpty()) {
                List<Map<String, Object>> blocks = new ArrayList<>();
                if (message.get("content") != null && !String.valueOf(message.get("content")).isEmpty()) {
                    Map<String, Object> text = new LinkedHashMap<>();
                    text.put("type", "text");
                    text.put("text", message.get("content"));
                    blocks.add(text);
                }
                for (Object rawCall : toolCalls) {
                    if (!(rawCall instanceof Map<?, ?> call)) continue;
                    Object fnRaw = call.get("function");
                    Map<String, Object> fn = fnRaw instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
                    Object rawArgs = fn.get("arguments");
                    Object arguments = rawArgs instanceof String s ? parseArguments(s) : (rawArgs == null ? new LinkedHashMap<>() : rawArgs);
                    Map<String, Object> block = new LinkedHashMap<>();
                    block.put("type", "tool_use");
                    block.put("id", call.get("id"));
                    block.put("name", fn.get("name"));
                    block.put("input", arguments);
                    blocks.add(block);
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", "assistant");
                item.put("content", blocks);
                clean.add(item);
            } else {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", role);
                item.put("content", message.get("content") == null ? "" : message.get("content"));
                clean.add(item);
            }
        }
        List<Map<String, Object>> all = new ArrayList<>(baseTools == null ? AgentTools.TOOLS : baseTools);
        all.addAll(extraTools);
        List<Map<String, Object>> anthropicTools = new ArrayList<>();
        for (Map<String, Object> t : all) {
            Map<String, Object> fn = AgentTools.function(t);
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("name", fn.get("name"));
            tool.put("description", fn.get("description"));
            tool.put("input_schema", fn.get("parameters"));
            anthropicTools.add(tool);
        }
        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model);
        requestBody.put("max_tokens", 4096);
        requestBody.put("system", system);
        requestBody.put("messages", clean);
        if (!anthropicTools.isEmpty()) requestBody.put("tools", anthropicTools);
        if (onTextDelta != null || onReasoningDelta != null) {
            return streamAnthropic(apiKey, baseUrl, requestBody, onTextDelta, onReasoningDelta);
        }
        JsonNode payload = postJson(baseUrl + "/messages", apiKey, Map.of("anthropic-version", "2023-06-01"), requestBody);
        List<String> texts = new ArrayList<>();
        List<Map<String, Object>> calls = new ArrayList<>();
        for (JsonNode block : payload.path("content")) {
            String type = block.path("type").asText("");
            if ("text".equals(type)) {
                texts.add(block.path("text").asText(""));
            } else if ("tool_use".equals(type)) {
                Map<String, Object> call = new LinkedHashMap<>();
                call.put("id", block.path("id").asText(""));
                call.put("name", block.path("name").asText(""));
                call.put("arguments", Json.toJava(block.path("input")));
                calls.add(call);
            }
        }
        JsonNode usage = payload.path("usage");
        return new ModelReply(texts.isEmpty() ? null : String.join("\n", texts), null, calls, anthropicUsage(usage));
    }

    private ModelReply streamAnthropic(String apiKey, String baseUrl, Map<String, Object> body,
                                       DeltaSink onTextDelta, DeltaSink onReasoningDelta) throws IOException, InterruptedException {
        Map<String, Object> requestBody = new LinkedHashMap<>(body);
        requestBody.put("stream", true);
        List<String> textParts = new ArrayList<>();
        List<String> reasoningParts = new ArrayList<>();
        Map<Integer, Map<String, Object>> tools = new TreeMap<>();
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("input_tokens", 0);
        usage.put("output_tokens", 0);
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/messages"))
                .timeout(Duration.ofSeconds(120))
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(requestBody), StandardCharsets.UTF_8))
                .build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() >= 300) throw httpFailure(response);
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("data:")) continue;
                JsonNode event;
                try {
                    event = Json.MAPPER.readTree(line.substring(5).strip());
                } catch (Exception e) {
                    continue;
                }
                String kind = event.path("type").asText("");
                if ("message_start".equals(kind)) {
                    JsonNode u = event.path("message").path("usage");
                    u.fields().forEachRemaining(e -> usage.put(e.getKey(), Json.toJava(e.getValue())));
                } else if ("content_block_start".equals(kind)) {
                    JsonNode block = event.path("content_block");
                    if ("tool_use".equals(block.path("type").asText(""))) {
                        int index = event.path("index").asInt(0);
                        Map<String, Object> tool = new LinkedHashMap<>();
                        String id = block.path("id").asText("");
                        tool.put("id", id.isEmpty() ? randomId() : id);
                        tool.put("name", block.path("name").asText(""));
                        tool.put("raw", "");
                        tool.put("input", Json.toJava(block.path("input")));
                        tools.put(index, tool);
                    }
                } else if ("content_block_delta".equals(kind)) {
                    JsonNode delta = event.path("delta");
                    String deltaType = delta.path("type").asText("");
                    if ("text_delta".equals(deltaType)) {
                        String text = delta.path("text").asText("");
                        textParts.add(text);
                        if (!text.isEmpty() && onTextDelta != null) onTextDelta.accept(text);
                    } else if ("thinking_delta".equals(deltaType)) {
                        String text = delta.path("thinking").asText("");
                        reasoningParts.add(text);
                        if (!text.isEmpty() && onReasoningDelta != null) onReasoningDelta.accept(text);
                    } else if ("input_json_delta".equals(deltaType)) {
                        int index = event.path("index").asInt(0);
                        Map<String, Object> tool = tools.computeIfAbsent(index, k -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", randomId());
                            m.put("name", "");
                            m.put("raw", "");
                            m.put("input", new LinkedHashMap<>());
                            return m;
                        });
                        tool.put("raw", String.valueOf(tool.get("raw")) + delta.path("partial_json").asText(""));
                    }
                } else if ("message_delta".equals(kind)) {
                    event.path("usage").fields().forEachRemaining(e -> usage.put(e.getKey(), Json.toJava(e.getValue())));
                }
            }
        }
        List<Map<String, Object>> calls = new ArrayList<>();
        for (Map<String, Object> item : tools.values()) {
            Map<String, Object> call = new LinkedHashMap<>();
            call.put("id", item.get("id"));
            call.put("name", item.get("name"));
            String raw = String.valueOf(item.get("raw"));
            call.put("arguments", raw.isEmpty() ? item.get("input") : parseArguments(raw));
            calls.add(call);
        }
        JsonNode usageNode = Json.MAPPER.valueToTree(usage);
        return new ModelReply(joinOrNull(textParts), joinOrNull(reasoningParts), calls, anthropicUsage(usageNode));
    }

    // ------------------------------------------------------------ helpers

    private JsonNode postJson(String url, String apiKey, Map<String, String> extraHeaders, Object body)
            throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(120))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(body), StandardCharsets.UTF_8));
        if (extraHeaders != null) extraHeaders.forEach(builder::header);
        HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() >= 300) {
            String requestId = response.headers().firstValue("x-request-id").orElse(response.headers().firstValue("request-id").orElse(null));
            throw new HttpFailure(response.statusCode(), requestId, response.body() == null ? "" : response.body());
        }
        try {
            return Json.MAPPER.readTree(response.body());
        } catch (Exception e) {
            throw new IOException("Invalid JSON from model provider", e);
        }
    }

    private HttpFailure httpFailure(HttpResponse<InputStream> response) {
        String body = "";
        try {
            byte[] bytes = response.body().readNBytes(800);
            body = new String(bytes, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
        String requestId = response.headers().firstValue("x-request-id").orElse(response.headers().firstValue("request-id").orElse(null));
        return new HttpFailure(response.statusCode(), requestId, body);
    }

    private static String modelError(RuntimeException exc) {
        if (exc instanceof HttpFailure f) {
            String detail = f.body == null ? "" : (f.body.length() > 800 ? f.body.substring(0, 800) : f.body);
            String suffix = f.requestId != null && !f.requestId.isEmpty() ? " request_id=" + f.requestId : "";
            return ("Model provider returned HTTP " + f.status + "." + suffix + " " + detail).trim();
        }
        return "Model provider network error: " + exc.getMessage();
    }

    private static Object parseArguments(String raw) {
        if (raw == null || raw.isBlank()) return new LinkedHashMap<>();
        try {
            return Json.toJava(Json.MAPPER.readTree(raw));
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    private static String joinOrNull(List<String> parts) {
        if (parts.isEmpty()) return null;
        String joined = String.join("", parts);
        return joined.isEmpty() ? null : joined;
    }

    private static Map<String, Object> emptyUsage() {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("input_tokens", 0);
        usage.put("output_tokens", 0);
        usage.put("total_tokens", 0);
        return usage;
    }

    private static Map<String, Object> modelUsage(int inputTokens, int outputTokens, int totalTokens,
                                                  Map<String, Object> cache) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("input_tokens", inputTokens);
        usage.put("output_tokens", outputTokens);
        usage.put("total_tokens", totalTokens);
        Object cached = cache.get("cached_input_tokens");
        Object cacheWrite = cache.get("cache_write_input_tokens");
        Object uncached = cache.get("uncached_input_tokens");
        if (cached != null) {
            int c = RuntimePolicyInt.of(cached);
            usage.put("cached_input_tokens", c);
            usage.put("cache_read_input_tokens", c);
            usage.put("uncached_input_tokens", uncached != null ? RuntimePolicyInt.of(uncached) : Math.max(0, inputTokens - c));
        }
        if (cacheWrite != null) {
            usage.put("cache_write_input_tokens", RuntimePolicyInt.of(cacheWrite));
        }
        return usage;
    }

    private static Map<String, Object> anthropicUsage(JsonNode usage) {
        int baseInput = usage.path("input_tokens").asInt(0);
        int out = usage.path("output_tokens").asInt(0);
        JsonNode cacheRead = usage.get("cache_read_input_tokens");
        JsonNode cacheWrite = usage.get("cache_creation_input_tokens");
        boolean cacheReported = (cacheRead != null && !cacheRead.isNull()) || (cacheWrite != null && !cacheWrite.isNull());
        int cr = cacheRead == null || cacheRead.isNull() ? 0 : cacheRead.asInt(0);
        int cw = cacheWrite == null || cacheWrite.isNull() ? 0 : cacheWrite.asInt(0);
        int inp = cacheReported ? baseInput + cr + cw : baseInput;
        Map<String, Object> cache = new LinkedHashMap<>();
        cache.put("cached_input_tokens", cacheReported ? cr : null);
        cache.put("cache_write_input_tokens", cacheWrite != null && !cacheWrite.isNull() ? cw : null);
        cache.put("uncached_input_tokens", cacheReported ? baseInput + cw : null);
        return modelUsage(inp, out, inp + out, cache);
    }

    private static Map<String, Object> openaiCacheUsage(JsonNode usage, String detailsName) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (usage == null || usage.isNull()) {
            out.put("cached_input_tokens", null);
            out.put("cache_write_input_tokens", null);
            out.put("uncached_input_tokens", null);
            return out;
        }
        JsonNode details = usage.path(detailsName);
        Long cached = null;
        if (usage.has("prompt_cache_hit_tokens") && !usage.get("prompt_cache_hit_tokens").isNull()) {
            cached = usage.get("prompt_cache_hit_tokens").asLong();
        } else if (details.has("cached_tokens") && !details.get("cached_tokens").isNull()) {
            cached = details.get("cached_tokens").asLong();
        } else if (usage.has("cached_tokens") && !usage.get("cached_tokens").isNull()) {
            cached = usage.get("cached_tokens").asLong();
        }
        Long cacheWrite = details.has("cache_creation_input_tokens") && !details.get("cache_creation_input_tokens").isNull()
                ? details.get("cache_creation_input_tokens").asLong() : null;
        Long cacheMiss = usage.has("prompt_cache_miss_tokens") && !usage.get("prompt_cache_miss_tokens").isNull()
                ? usage.get("prompt_cache_miss_tokens").asLong() : null;
        out.put("cached_input_tokens", cached != null ? cached : (cacheWrite != null ? 0L : null));
        out.put("cache_write_input_tokens", cacheWrite);
        out.put("uncached_input_tokens", cacheMiss);
        return out;
    }

    private static final class RuntimePolicyInt {
        static int of(Object v) {
            if (v == null) return 0;
            if (v instanceof Number n) return n.intValue();
            try {
                return (int) Double.parseDouble(String.valueOf(v));
            } catch (NumberFormatException e) {
                return 0;
            }
        }
    }
}
