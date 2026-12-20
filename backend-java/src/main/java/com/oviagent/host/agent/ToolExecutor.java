package com.oviagent.host.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.core.KnowledgeScan;
import com.oviagent.host.core.Sandbox;
import com.oviagent.host.util.Json;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 与 Python {@code ovi_agent.agent.ToolExecutor} 对齐：工具执行边界，先确认可见性与权限，
 * 再交给本地或外部实现。阻塞式（同步）实现由上层在虚拟/平台线程中调用。
 */
public class ToolExecutor {

    public interface ApprovalGate {
        boolean approve(String runId, String callId, Map<String, Object> arguments, String reason);
    }

    public interface PublishFile {
        Map<String, Object> publish(Path path, String title, String description, String runId);
    }

    public interface Remember {
        Map<String, Object> remember(String title, String summary, String content, String runId);
    }

    public interface Services {
        Object toolCall(String name, Map<String, Object> arguments, String runId, String mode);
        Map<String, Object> publishUrlArtifact(String url, String title, String description, String runId);
    }

    private static final Set<String> SERVICE_TOOLS = Set.of(
            "history_search", "history_read", "session_search", "memory_list", "memory_read", "memory_create",
            "memory_update", "memory_archive", "core_memory_update", "core_memory_remove",
            "task_create", "task_update", "task_get", "task_list", "wiki_search", "wiki_read", "wiki_propose",
            "skill_read", "skill_resource_read", "evidence_search", "evidence_read",
            "automation_create", "automation_list", "automation_get", "automation_pause", "automation_resume", "automation_cancel"
    );
    private static final Set<String> APPROVAL_SERVICE_TOOLS = Set.of(
            "memory_create", "memory_update", "memory_archive", "core_memory_update", "core_memory_remove",
            "automation_create", "automation_pause", "automation_resume", "automation_cancel"
    );

    private static final Pattern RESULT_A = Pattern.compile("class=\"result__a\"[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern RESULT_SNIPPET = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile("<[^>]+>");

    private final OviAgentProperties settings;
    private final ApprovalGate approve;
    private final PublishFile publish;
    private final Remember remember;
    public final McpManager mcp;
    public final ComputerClient computer;
    private final Services services;
    private final Sandbox sandbox;
    public final Set<String> activatedTools = ConcurrentHashMap.newKeySet();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();

    public ToolExecutor(OviAgentProperties settings, ApprovalGate approve, PublishFile publish, Remember remember,
                        McpManager mcp, ComputerClient computer, Services services) {
        this.settings = settings;
        this.approve = approve;
        this.publish = publish;
        this.remember = remember;
        this.mcp = mcp;
        this.computer = computer;
        this.services = services;
        this.sandbox = new Sandbox(settings.getWorkspaceDir());
    }

    public Sandbox sandbox() {
        return sandbox;
    }

    public List<List<Map<String, Object>>> toolDefinitions(String mode) {
        List<Map<String, Object>> available = AgentTools.builtinToolDefinitions(mode);
        List<Map<String, Object>> base = new ArrayList<>();
        List<Map<String, Object>> extra = new ArrayList<>();
        if (settings.isBenchmarkContainer()) {
            for (Map<String, Object> item : available) {
                if (AgentTools.BENCHMARK_TOOLS.contains(AgentTools.functionName(item))) base.add(item);
            }
            return List.<List<Map<String, Object>>>of(base, extra);
        }
        for (Map<String, Object> item : available) {
            String name = AgentTools.functionName(item);
            if (AgentTools.CORE_TOOLS.contains(name) || activatedTools.contains(name)) base.add(item);
        }
        if (!"plan".equals(mode)) {
            List<Map<String, Object>> external = new ArrayList<>(mcp.toolDefinitions());
            external.addAll(computer.toolDefinitions());
            for (Map<String, Object> item : external) {
                if (activatedTools.contains(AgentTools.functionName(item))) extra.add(item);
            }
        }
        return List.<List<Map<String, Object>>>of(base, extra);
    }

    public Map<String, Object> activateTools(String query, String mode) {
        // 可选工具按需激活，避免每次模型请求都携带完整工具声明。
        if (settings.isBenchmarkContainer()) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("activated", new ArrayList<>());
            out.put("matching_count", 0);
            out.put("message", "Benchmark runs use a fixed set of local repository tools.");
            return out;
        }
        List<Map<String, Object>> options = new ArrayList<>(AgentTools.builtinToolDefinitions(mode));
        if (!"plan".equals(mode)) {
            options.addAll(mcp.toolDefinitions());
            options.addAll(computer.toolDefinitions());
        }
        List<String> terms = new ArrayList<>();
        String queryText = query == null ? "" : query.strip();
        for (String term : queryText.split("\\s+")) {
            if (!term.isEmpty()) terms.add(term.toLowerCase(Locale.ROOT));
        }
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> definition : options) {
            String name = AgentTools.functionName(definition);
            Object desc = AgentTools.function(definition).get("description");
            String searchable = (name + " " + (desc == null ? "" : desc)).toLowerCase(Locale.ROOT);
            boolean matched = terms.isEmpty();
            for (String term : terms) if (searchable.contains(term)) { matched = true; break; }
            if (!"tool_catalog".equals(name) && matched) matches.add(definition);
        }
        List<String> chosen = new ArrayList<>();
        List<Map<String, Object>> limited = matches.subList(0, Math.min(8, matches.size()));
        for (Map<String, Object> d : limited) {
            String name = AgentTools.functionName(d);
            chosen.add(name);
            activatedTools.add(name);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("activated", chosen);
        out.put("matching_count", matches.size());
        out.put("message", "Activated tools are available on the next model step.");
        return out;
    }

    public Path resolve(String raw) {
        return sandbox.resolve(raw);
    }

    public String execute(String runId, String name, Map<String, Object> arguments, String callId, String mode) {
        // Plan 模式限制副作用；普通模式也必须先通过工具激活与审批门禁。
        if (settings.isBenchmarkContainer() && !AgentTools.BENCHMARK_TOOLS.contains(name)) {
            throw new SecurityException("Tool " + name + " is disabled during benchmark execution; inspect and edit the local repository instead");
        }
        if ("plan".equals(mode) && !AgentTools.PLAN_ALLOWED_TOOLS.contains(name) && !name.startsWith("computer_observe")) {
            throw new SecurityException("Tool " + name + " is not available in plan mode");
        }
        if ("tool_catalog".equals(name)) {
            return Json.dumps(activateTools(str(arguments.get("query")), mode));
        }
        Set<String> visible = new java.util.HashSet<>();
        for (List<Map<String, Object>> group : toolDefinitions(mode)) {
            for (Map<String, Object> definition : group) visible.add(AgentTools.functionName(definition));
        }
        if (!visible.contains(name)) {
            throw new SecurityException("Tool " + name + " is not active; call tool_catalog first");
        }
        if (name.startsWith("computer_")) {
            if (!"computer_observe".equals(name)) {
                Map<String, Object> args = new LinkedHashMap<>(arguments);
                args.put("tool_name", name);
                if (!approve.approve(runId, callId, args, "执行电脑操作 " + name)) return "Denied by user";
            }
            return computer.tool(runId, name, arguments);
        }
        if (name.startsWith("mcp__")) {
            String permission = mcp.permission(name);
            if ("forbidden".equals(permission)) throw new SecurityException("MCP tool is forbidden by policy");
            if ("human_approval".equals(permission)) {
                Map<String, Object> args = new LinkedHashMap<>(arguments);
                args.put("tool_name", name);
                if (!approve.approve(runId, callId, args, "调用 MCP 工具 " + name)) return "Denied by user";
            }
            String result = mcp.call(name, arguments);
            if (Json.truthy(Json.toMap(Json.loads(result, null)).get("isError"))) throw new McpManager.McpToolError(result);
            return result;
        }
        switch (name) {
            case "read_file": {
                Path path = sandbox.resolve(str(arguments.get("path")), true);
                if (!Files.isRegularFile(path)) throw new IllegalArgumentException("Not a file: " + path);
                try {
                    return Files.readString(path, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new IllegalStateException(e.getMessage());
                }
            }
            case "list_files": {
                Path path = sandbox.resolve(str(arguments.getOrDefault("path", ".")), true);
                if (!Files.isDirectory(path)) throw new IllegalArgumentException("Not a directory: " + path);
                try (var stream = Files.list(path)) {
                    List<Path> entries = stream.sorted().limit(500).toList();
                    List<String> lines = new ArrayList<>();
                    for (Path item : entries) {
                        String relative = settings.getWorkspaceDir().toAbsolutePath().normalize().relativize(item.toAbsolutePath().normalize()).toString();
                        lines.add(relative + (Files.isDirectory(item) ? "/" : ""));
                    }
                    return String.join("\n", lines);
                } catch (IOException e) {
                    throw new IllegalStateException(e.getMessage());
                }
            }
            case "write_file": {
                requireApproval(runId, callId, name, arguments, "写入工作区文件");
                Path path = sandbox.resolve(str(arguments.get("path")));
                String content = str(arguments.get("content"));
                try {
                    if (path.getParent() != null) Files.createDirectories(path.getParent());
                    Files.writeString(path, content, StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new IllegalStateException(e.getMessage());
                }
                return "Wrote " + content.getBytes(StandardCharsets.UTF_8).length + " bytes to " + path.getFileName();
            }
            case "shell": {
                requireApproval(runId, callId, name, arguments, "执行本地命令");
                String command = str(arguments.get("command"));
                List<String> argv = new ArrayList<>();
                if (settings.isBenchmarkContainer()) {
                    argv.add("/bin/sh");
                    argv.add("-lc");
                    argv.add(command);
                } else {
                    argv.addAll(splitCommand(command));
                }
                if (argv.isEmpty()) return "Empty command";
                double timeout = arguments.get("timeout_seconds") instanceof Number n ? n.doubleValue() : 120;
                Sandbox.ProcessResult result = sandbox.run(argv.get(0), argv.subList(1, argv.size()), null, null, timeout,
                        settings.isBenchmarkContainer() ? "host" : "workspace", "allowed");
                String output = result.stdout + (result.stderr.isEmpty() ? "" : "\n[stderr]\n" + result.stderr);
                if (output.length() > 40_000) output = output.substring(output.length() - 40_000);
                return "exit_code=" + result.returncode + "\n" + output;
            }
            case "get_current_time": {
                String timezone = arguments.get("timezone") == null ? "UTC" : String.valueOf(arguments.get("timezone"));
                try {
                    ZonedDateTime current = ZonedDateTime.now(ZoneId.of(timezone));
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("timezone", timezone);
                    out.put("iso", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(current));
                    out.put("utc", DateTimeFormatter.ISO_INSTANT.format(java.time.Instant.now()));
                    return Json.dumps(out);
                } catch (Exception e) {
                    throw new IllegalArgumentException("Unknown timezone: " + timezone);
                }
            }
            case "web_search": {
                int limit = arguments.get("limit") instanceof Number n ? n.intValue() : 5;
                return webSearch(str(arguments.get("query")), limit);
            }
            case "http_request": {
                String method = str(arguments.getOrDefault("method", "GET")).toUpperCase(Locale.ROOT);
                if (!Set.of("GET", "HEAD").contains(method)) {
                    requireApproval(runId, callId, name, arguments, "发送 " + method + " 网络请求");
                }
                return httpRequest(method, arguments);
            }
            case "publish_file": {
                Path path = sandbox.resolve(str(arguments.get("path")));
                Map<String, Object> artifact = publish.publish(path, str(arguments.getOrDefault("title", path.getFileName().toString())),
                        arguments.get("description") == null ? null : String.valueOf(arguments.get("description")), runId);
                return "Published artifact " + artifact.get("id");
            }
            case "artifact_publish": {
                Object pathValue = arguments.get("path"), urlValue = arguments.get("url");
                boolean hasPath = pathValue != null && !String.valueOf(pathValue).isEmpty();
                boolean hasUrl = urlValue != null && !String.valueOf(urlValue).isEmpty();
                if (hasPath == hasUrl) throw new IllegalArgumentException("Provide exactly one of path or url");
                Map<String, Object> artifact;
                if (hasPath) {
                    Path resolved = sandbox.resolve(String.valueOf(pathValue));
                    String title = arguments.get("title") == null ? Path.of(String.valueOf(pathValue)).getFileName().toString()
                            : String.valueOf(arguments.get("title"));
                    artifact = publish.publish(resolved, title,
                            arguments.get("description") == null ? null : String.valueOf(arguments.get("description")), runId);
                } else {
                    validatePublicUrl(String.valueOf(urlValue));
                    String title = arguments.get("title") == null ? String.valueOf(urlValue) : String.valueOf(arguments.get("title"));
                    artifact = services.publishUrlArtifact(String.valueOf(urlValue), title,
                            arguments.get("description") == null ? null : String.valueOf(arguments.get("description")), runId);
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("artifact", artifact);
                return Json.dumps(out);
            }
            case "remember": {
                Map<String, Object> memory = remember.remember(str(arguments.getOrDefault("title", "Memory")),
                        str(arguments.getOrDefault("summary", "")), str(arguments.getOrDefault("content", "")), runId);
                return "Proposed memory " + memory.get("id") + " for human review";
            }
            default:
                break;
        }
        if (services != null && SERVICE_TOOLS.contains(name)) {
            if (APPROVAL_SERVICE_TOOLS.contains(name)) {
                requireApproval(runId, callId, name, arguments, "执行持久化操作 " + name);
            }
            Object result = services.toolCall(name, arguments, runId, mode);
            return result instanceof String s ? s : Json.dumps(result);
        }
        return "Unknown tool: " + name;
    }

    private void requireApproval(String runId, String callId, String name, Map<String, Object> arguments, String reason) {
        Map<String, Object> args = new LinkedHashMap<>(arguments);
        args.put("tool_name", name);
        if (!approve.approve(runId, callId, args, reason)) throw new SecurityException("Denied by user");
    }

    // ------------------------------------------------------------ web_search

    private String webSearch(String query, int limit) {
        if (query == null || query.strip().isEmpty()) throw new IllegalArgumentException("query is required");
        limit = Math.max(1, Math.min(limit, 10));
        String provider = settings.getSearchProvider() == null ? "auto" : settings.getSearchProvider().toLowerCase(Locale.ROOT);
        if (!Set.of("auto", "tavily", "duckduckgo").contains(provider)) {
            throw new IllegalArgumentException("OVI_AGENT_SEARCH_PROVIDER must be auto, tavily, or duckduckgo");
        }
        if ("tavily".equals(provider) && (settings.getTavilyApiKey() == null || settings.getTavilyApiKey().isEmpty())) {
            throw new IllegalArgumentException("Tavily API key is required");
        }
        if (Set.of("auto", "tavily").contains(provider) && settings.getTavilyApiKey() != null && !settings.getTavilyApiKey().isEmpty()) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("api_key", settings.getTavilyApiKey());
                body.put("query", query);
                body.put("max_results", limit);
                JsonNode payload = postJson("https://api.tavily.com/search", body, Map.of());
                List<Map<String, Object>> results = new ArrayList<>();
                for (JsonNode item : payload.path("results")) {
                    String title = item.path("title").asText("").strip();
                    String url = searchResultUrl(item.path("url").asText(""));
                    if (title.isEmpty() || url == null) continue;
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("title", title);
                    row.put("url", url);
                    row.put("snippet", item.path("content").asText(""));
                    row.put("score", Json.toJava(item.get("score")));
                    results.add(row);
                    if (results.size() >= limit) break;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("query", query);
                out.put("provider", "tavily");
                out.put("results", results);
                return Json.dumps(out);
            } catch (RuntimeException e) {
                if ("tavily".equals(provider)) throw new RuntimeException("Tavily search failed: " + e.getMessage());
            }
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://html.duckduckgo.com/html/"))
                    .timeout(Duration.ofSeconds(30))
                    .header("User-Agent", "Mozilla/5.0 Ovi-Agent/0.1")
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("q=" + java.net.URLEncoder.encode(query, StandardCharsets.UTF_8)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) throw new RuntimeException("DuckDuckGo HTTP " + response.statusCode());
            String html = response.body();
            Matcher linkMatcher = RESULT_A.matcher(html);
            Matcher snippetMatcher = RESULT_SNIPPET.matcher(html);
            List<String> links = new ArrayList<>();
            List<String> titles = new ArrayList<>();
            while (linkMatcher.find()) {
                links.add(linkMatcher.group(1));
                titles.add(linkMatcher.group(2));
            }
            List<String> snippets = new ArrayList<>();
            while (snippetMatcher.find()) snippets.add(snippetMatcher.group(1));
            List<Map<String, Object>> results = new ArrayList<>();
            for (int index = 0; index < links.size(); index++) {
                String cleanTitle = unescapeHtml(TAG.matcher(titles.get(index)).replaceAll("")).strip();
                String cleanSnippet = unescapeHtml(TAG.matcher(index < snippets.size() ? snippets.get(index) : "").replaceAll("")).strip();
                String cleanUrl = searchResultUrl(unescapeHtml(links.get(index)));
                if (cleanTitle.isEmpty() || cleanUrl == null) continue;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("title", cleanTitle);
                row.put("url", cleanUrl);
                row.put("snippet", cleanSnippet);
                results.add(row);
                if (results.size() >= limit) break;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("query", query);
            out.put("provider", "duckduckgo");
            out.put("results", results);
            return Json.dumps(out);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Web search failed: " + e.getMessage());
        }
    }

    /** Return an HTTP result URL, unwrapping DuckDuckGo's redirect links. */
    static String searchResultUrl(String raw) {
        String candidate = raw == null ? "" : raw.strip();
        if (candidate.startsWith("//")) candidate = "https:" + candidate;
        try {
            URI parsed = URI.create(candidate);
            String host = parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
            if (Set.of("duckduckgo.com", "www.duckduckgo.com").contains(host) && parsed.getPath() != null && parsed.getPath().startsWith("/l/")) {
                candidate = queryParam(parsed.getRawQuery(), "uddg");
                if (candidate == null) return null;
                parsed = URI.create(candidate);
            }
            String scheme = parsed.getScheme();
            if (!Set.of("http", "https").contains(scheme == null ? "" : scheme.toLowerCase(Locale.ROOT))) return null;
            if (parsed.getHost() == null || parsed.getRawUserInfo() != null) return null;
            return candidate;
        } catch (Exception e) {
            return null;
        }
    }

    private static String queryParam(String query, String name) {
        if (query == null) return null;
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String key = eq >= 0 ? pair.substring(0, eq) : pair;
            if (name.equals(java.net.URLDecoder.decode(key, StandardCharsets.UTF_8))) {
                return eq >= 0 ? java.net.URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8) : "";
            }
        }
        return null;
    }

    private static String unescapeHtml(String text) {
        return text.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'");
    }

    // ------------------------------------------------------------ http_request

    private String httpRequest(String method, Map<String, Object> arguments) {
        String url = str(arguments.get("url"));
        Map<String, String> headers = new LinkedHashMap<>();
        if (arguments.get("headers") instanceof Map<?, ?> hm) {
            for (Map.Entry<?, ?> e : hm.entrySet()) headers.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
        }
        String body = arguments.get("body") == null ? null : String.valueOf(arguments.get("body"));
        HttpResponse<byte[]> response = null;
        try {
            for (int hop = 0; hop < 10; hop++) {
                validatePublicUrl(url);
                HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30));
                headers.forEach(builder::header);
                HttpRequest.BodyPublisher publisher = body == null ? HttpRequest.BodyPublishers.noBody()
                        : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8);
                builder.method(method, publisher);
                HttpResponse<byte[]> raw = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
                response = raw;
                int status = raw.statusCode();
                String location = raw.headers().firstValue("location").orElse(null);
                if (!Set.of(301, 302, 303, 307, 308).contains(status) || location == null || location.isEmpty()) break;
                String destination = URI.create(url).resolve(location).toString();
                validatePublicUrl(destination);
                URI origin = URI.create(url), target = URI.create(destination);
                if (!String.valueOf(origin.getScheme()).equals(String.valueOf(target.getScheme()))
                        || !String.valueOf(origin.getHost()).equals(String.valueOf(target.getHost()))
                        || origin.getPort() != target.getPort()) {
                    headers.keySet().removeIf(k -> Set.of("authorization", "cookie", "proxy-authorization").contains(k.toLowerCase(Locale.ROOT)));
                }
                if (status == 303 || (Set.of(301, 302).contains(status) && !Set.of("GET", "HEAD").contains(method))) {
                    method = "GET";
                    body = null;
                }
                url = destination;
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("HTTP request failed: " + e.getMessage());
        }
        if (response == null) throw new IllegalArgumentException("Too many HTTP redirects");
        String contentType = response.headers().firstValue("content-type").orElse("");
        byte[] rawBytes = response.body();
        String text = new String(rawBytes, StandardCharsets.UTF_8);
        String bodyText = (contentType.contains("text") || contentType.contains("json"))
                ? (text.length() > 50_000 ? text.substring(0, 50_000) : text)
                : "<" + rawBytes.length + " binary bytes>";
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", response.statusCode());
        Map<String, Object> headerMap = new LinkedHashMap<>();
        response.headers().map().forEach((k, v) -> headerMap.put(k, v.size() == 1 ? v.get(0) : v));
        out.put("headers", headerMap);
        out.put("body", bodyText);
        return Json.dumps(out);
    }

    private void validatePublicUrl(String url) {
        URI parsed;
        try {
            parsed = URI.create(url);
        } catch (Exception e) {
            throw new IllegalArgumentException("Only public http(s) URLs are allowed");
        }
        String scheme = parsed.getScheme() == null ? "" : parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!Set.of("http", "https").contains(scheme) || parsed.getHost() == null || parsed.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Only public http(s) URLs are allowed");
        }
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if (settings.isHttpAllowPrivateNetwork()) return;
        if (Set.of("localhost", "localhost.localdomain").contains(host) || host.endsWith(".local")) {
            throw new SecurityException("Local network URLs are not allowed");
        }
        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host);
        } catch (Exception e) {
            throw new IllegalArgumentException("Cannot resolve host: " + host);
        }
        for (InetAddress address : addresses) {
            if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                    || address.isMulticastAddress() || address.isSiteLocalAddress()
                    || isPrivateOrReserved(address)) {
                throw new SecurityException("Private or reserved network addresses are not allowed");
            }
        }
    }

    private static boolean isPrivateOrReserved(InetAddress address) {
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            int b0 = raw[0] & 0xff, b1 = raw[1] & 0xff;
            if (b0 == 10) return true;
            if (b0 == 127) return true;
            if (b0 == 172 && b1 >= 16 && b1 <= 31) return true;
            if (b0 == 192 && b1 == 168) return true;
            if (b0 == 169 && b1 == 254) return true;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;
            if (b0 >= 224) return true;
            if (b0 == 0) return true;
        } else if (raw.length == 16) {
            int b0 = raw[0] & 0xff;
            if ((b0 & 0xfe) == 0xfc) return true; // fc00::/7 unique local
            if (b0 == 0xfe && (raw[1] & 0xc0) == 0x80) return true; // link local
            if (b0 == 0xff) return true; // multicast
        }
        return false;
    }

    private JsonNode postJson(String url, Object body, Map<String, String> headers) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(body), StandardCharsets.UTF_8));
            headers.forEach(builder::header);
            HttpResponse<String> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 300) throw new RuntimeException("HTTP " + response.statusCode());
            return Json.MAPPER.readTree(response.body());
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e.getMessage());
        }
    }

    /** POSIX 风格命令切分（对应 Python shlex.split）；Windows 下也按空白切分。 */
    static List<String> splitCommand(String command) {
        List<String> out = new ArrayList<>();
        if (command == null) return out;
        StringBuilder current = new StringBuilder();
        boolean inSingle = false, inDouble = false, hasToken = false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (inSingle) {
                if (c == '\'') inSingle = false;
                else current.append(c);
            } else if (inDouble) {
                if (c == '"') inDouble = false;
                else if (c == '\\' && i + 1 < command.length()) { current.append(command.charAt(++i)); }
                else current.append(c);
            } else if (c == '\'') {
                inSingle = true;
                hasToken = true;
            } else if (c == '"') {
                inDouble = true;
                hasToken = true;
            } else if (c == '\\' && i + 1 < command.length()) {
                current.append(command.charAt(++i));
                hasToken = true;
            } else if (Character.isWhitespace(c)) {
                if (current.length() > 0 || hasToken) {
                    out.add(current.toString());
                    current.setLength(0);
                    hasToken = false;
                }
            } else {
                current.append(c);
                hasToken = true;
            }
        }
        if (current.length() > 0 || hasToken) out.add(current.toString());
        return out;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
