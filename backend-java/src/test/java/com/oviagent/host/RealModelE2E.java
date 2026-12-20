package com.oviagent.host;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 真实模型端到端冒烟：不依赖 JUnit，以 main 方式运行。
 * 启动独立的 Application（SQLite 在临时目录），通过 WebSocket /rpc 像桌面端一样调用 70 个方法里的关键路径：
 * system.info -> model_settings.test -> conversation.create -> conversation.send（真实模型 + 工具调用）-> run.get/trace.get。
 */
public final class RealModelE2E {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AtomicInteger IDS = new AtomicInteger(0);
    private static final ConcurrentHashMap<Integer, CompletableFuture<JsonNode>> PENDING = new ConcurrentHashMap<>();
    private static final List<JsonNode> NOTIFICATIONS = new ArrayList<>();
    private static HttpClient HTTP;
    private static WebSocket WS;
    private static String URL;

    public static void main(String[] args) throws Exception {
        String host = env("E2E_HOST", "127.0.0.1");
        String port = env("E2E_PORT", "8765");
        URL = "ws://" + host + ":" + port + "/rpc";
        HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        String health = get("http://" + host + ":" + port + "/health");
        System.out.println("HEALTH " + health);
        check(health.contains("ok"), "health 应返回 ok");

        connect();
        JsonNode info = rpc("system.info");
        System.out.println("SYSTEM " + info.path("result").path("version") + " rpcs=" + info.path("result").path("rpc_methods").size());
        check(info.path("result").isObject(), "system.info 失败: " + info);

        // 模型设置：写入真实配置并测试连通性
        ObjectNode providers = MAPPER.createObjectNode();
        var arr = providers.putArray("providers");
        ObjectNode qwen = arr.addObject();
        qwen.put("provider", "qwen");
        qwen.put("model", env("E2E_MODEL", "qwen4-35b-a3b"));
        qwen.put("base_url", env("E2E_BASE_URL", ""));
        qwen.put("api_style", "chat_completions");
        var params = MAPPER.createObjectNode();
        params.put("default_provider", "qwen");
        params.setAll(providers);
        JsonNode updated = rpc("model_settings.update", params);
        System.out.println("MODEL_UPDATE active=" + updated.path("result").path("active_provider").asText() + "/" + updated.path("result").path("active_model").asText());
        check("qwen".equals(updated.path("result").path("active_provider").asText()), "model_settings.update 失败: " + updated);

        ObjectNode test = MAPPER.createObjectNode();
        test.put("provider", "qwen");
        test.put("base_url", env("E2E_BASE_URL", ""));
        test.put("model", env("E2E_MODEL", "qwen4-35b-a3b"));
        test.put("api_key", env("E2E_API_KEY", ""));
        JsonNode tested = rpc("model_settings.test", test);
        System.out.println("MODEL_TEST " + tested.path("result").toString());
        check(tested.path("result").path("success").asBoolean(false), "model_settings.test 未成功: " + tested);

        // 会话与真实模型对话
        ObjectNode create = MAPPER.createObjectNode();
        create.put("title", "真实模型端到端");
        JsonNode created = rpc("conversation.create", create);
        String cid = created.path("result").path("conversation").path("id").asText();
        System.out.println("CONVERSATION " + cid);
        check(!cid.isEmpty(), "conversation.create 失败: " + created);

        ObjectNode send = MAPPER.createObjectNode();
        send.put("conversation_id", cid);
        send.put("content", "请用 list_files 工具列出当前工作区目录下的文件，然后用一句话总结。");
        JsonNode sent = rpc("conversation.send", send);
        String content = sent.path("result").path("content").asText("");
        String runId = sent.path("result").path("run").path("id").asText("");
        System.out.println("RUN " + runId + " status=" + sent.path("result").path("run").path("status").asText()
                + " stop=" + sent.path("result").path("run").path("stop_reason").asText());
        System.out.println("ANSWER " + content.replace("\n", " "));
        check(!runId.isEmpty(), "conversation.send 未返回 run: " + sent);
        check(!content.isEmpty(), "模型回答为空");

        JsonNode run = rpc("run.get", MAPPER.createObjectNode().put("run_id", runId));
        System.out.println("RUN_GET status=" + run.path("result").path("run").path("status").asText());

        ObjectNode traceReq = MAPPER.createObjectNode();
        traceReq.put("run_id", runId);
        JsonNode trace = rpc("trace.get", traceReq);
        JsonNode events = trace.path("result").path("events");
        System.out.println("TRACE events=" + events.size());
        int toolCalls = 0, toolResults = 0, modelRequests = 0;
        for (JsonNode e : events) {
            String type = e.path("type").asText();
            if ("tool_call".equals(type)) toolCalls++;
            if ("tool_result".equals(type)) toolResults++;
            if ("model_request".equals(type)) modelRequests++;
        }
        System.out.println("TRACE model_requests=" + modelRequests + " tool_calls=" + toolCalls + " tool_results=" + toolResults);
        JsonNode usage = trace.path("result").path("usage_summary");
        System.out.println("USAGE " + usage.path("provider_total").toString());

        check(modelRequests >= 1, "没有模型请求事件");
        check(toolCalls >= 1, "模型没有触发工具调用（期望 list_files）");

        // 场景 2：真实模型发起需要审批的 shell 工具，轮询 approval.list 并批准（once）。
        ObjectNode create2 = MAPPER.createObjectNode();
        create2.put("title", "审批流端到端");
        String cid2 = rpc("conversation.create", create2).path("result").path("conversation").path("id").asText();
        ObjectNode send2 = MAPPER.createObjectNode();
        send2.put("conversation_id", cid2);
        send2.put("content", "请用 shell 工具执行 echo hello-ovi 并把输出原样告诉我。");
        CompletableFuture<JsonNode> sendFuture = new CompletableFuture<>();
        // conversation.send 会阻塞到审批完成，因此放到独立线程发起。
        Thread sender = new Thread(() -> {
            try {
                sendFuture.complete(rpc("conversation.send", send2));
            } catch (Exception e) {
                sendFuture.completeExceptionally(e);
            }
        });
        sender.start();
        String approvalId = null;
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline && approvalId == null) {
            Thread.sleep(800);
            JsonNode pending = rpc("approval.list", MAPPER.createObjectNode().put("status", "pending"));
            for (JsonNode item : pending.path("result").path("approvals")) {
                if ("shell".equals(item.path("tool_name").asText())) {
                    approvalId = item.path("id").asText();
                    System.out.println("APPROVAL_PENDING " + approvalId + " tool=" + item.path("tool_name").asText()
                            + " args=" + item.path("arguments").toString());
                    break;
                }
            }
        }
        check(approvalId != null && !approvalId.isEmpty(), "模型没有触发 shell 审批（60s 内未出现 pending approval）");
        ObjectNode approve = MAPPER.createObjectNode();
        approve.put("approval_id", approvalId);
        approve.put("scope", "once");
        JsonNode approved = rpc("approval.approve", approve);
        System.out.println("APPROVAL_APPROVED status=" + approved.path("result").path("approval").path("status").asText());
        JsonNode sent2 = sendFuture.get(180, TimeUnit.SECONDS);
        String content2 = sent2.path("result").path("content").asText("");
        String runId2 = sent2.path("result").path("run").path("id").asText("");
        System.out.println("RUN2 " + runId2 + " status=" + sent2.path("result").path("run").path("status").asText()
                + " stop=" + sent2.path("result").path("run").path("stop_reason").asText());
        System.out.println("ANSWER2 " + content2.replace("\n", " "));
        check(content2.contains("hello-ovi"), "模型回答未包含 shell 输出: " + content2);
        JsonNode trace2 = rpc("trace.get", MAPPER.createObjectNode().put("run_id", runId2));
        int toolResults2 = 0;
        for (JsonNode e : trace2.path("result").path("events")) {
            if ("tool_result".equals(e.path("type").asText())) {
                toolResults2++;
                JsonNode tr = e.path("tool_result");
                System.out.println("TOOL2 " + tr.path("tool_name").asText() + " success=" + tr.path("success").asBoolean()
                        + " output=" + tr.path("output").asText().replace("\n", " | "));
            }
        }
        check(toolResults2 >= 1, "审批通过后没有工具结果事件");

        System.out.println("E2E_RESULT=PASS");
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isEmpty() ? fallback : v;
    }

    private static void check(boolean ok, String message) {
        if (!ok) {
            throw new IllegalStateException("E2E FAILED: " + message);
        }
    }

    private static String get(String url) throws Exception {
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        return response.body();
    }

    private static void connect() throws Exception {
        WS = HTTP.newWebSocketBuilder()
                .buildAsync(URI.create(URL), new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            String text = buffer.toString();
                            buffer.setLength(0);
                            try {
                                JsonNode node = MAPPER.readTree(text);
                                if (node.has("id") && node.get("id").canConvertToInt()) {
                                    CompletableFuture<JsonNode> f = PENDING.remove(node.get("id").asInt());
                                    if (f != null) f.complete(node);
                                } else {
                                    synchronized (NOTIFICATIONS) {
                                        NOTIFICATIONS.add(node);
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        webSocket.request(1);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
    }

    private static JsonNode rpc(String method) throws Exception {
        return rpc(method, MAPPER.createObjectNode());
    }

    private static JsonNode rpc(String method, ObjectNode params) throws Exception {
        int id = IDS.incrementAndGet();
        ObjectNode request = MAPPER.createObjectNode();
        request.put("jsonrpc", "2.0");
        request.put("id", id);
        request.put("method", method);
        request.set("params", params);
        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        PENDING.put(id, future);
        synchronized (RealModelE2E.class) {
            WS.sendText(MAPPER.writeValueAsString(request), true).get(5, TimeUnit.SECONDS);
        }
        return future.get(180, TimeUnit.SECONDS);
    }
}
