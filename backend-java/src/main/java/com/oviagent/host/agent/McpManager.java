package com.oviagent.host.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.core.Sandbox;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 与 Python {@code ovi_agent.mcp} 对齐：MCP stdio 子进程、单 in-flight、工具发现与刷新、失败语义。
 * Java 版用平台线程 + 阻塞队列实现请求-响应匹配。
 */
public class McpManager {

    private static final Logger log = LoggerFactory.getLogger(McpManager.class);

    public static class McpToolError extends RuntimeException {
        private final String payload;

        public McpToolError(String payload) {
            super("MCP tool reported an error");
            this.payload = payload;
        }

        public String payload() {
            return payload;
        }
    }

    /** 维护一个 MCP 子进程、请求序号以及等待响应的调用。 */
    public static class McpProcess {
        public final Map<String, Object> config;
        private final Sandbox supervisor;
        private final ExecutorService executor;
        private Process process;
        private BufferedWriter stdin;
        private BufferedReader stdout;
        public List<Map<String, Object>> tools = new ArrayList<>();
        public volatile String error;
        private int sequence = 0;
        private final Object lock = new Object();
        private Path profilePath;
        public String startedAt;
        public int restartCount = 0;
        public String lastCallAt;
        private final Map<Integer, java.util.concurrent.CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
        private volatile boolean closed = false;

        public McpProcess(Map<String, Object> config, Sandbox supervisor) {
            this.config = config;
            this.supervisor = supervisor;
            String threadName = "mcp-" + config.get("name");
            this.executor = Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, threadName);
                t.setDaemon(true);
                return t;
            });
        }

        /** 启动 MCP 服务也走统一沙箱校验，避免插件绕过 Shell 的边界。 */
        public void start() {
            close();
            error = null;
            String command = String.valueOf(config.get("command"));
            List<String> args = new ArrayList<>();
            if (config.get("args") instanceof List<?> l) for (Object a : l) args.add(String.valueOf(a));
            Path cwd = config.get("cwd") != null && !String.valueOf(config.get("cwd")).isEmpty()
                    ? Path.of(String.valueOf(config.get("cwd"))).toAbsolutePath().normalize()
                    : supervisor.workspace();
            Map<String, Object> sandbox = config.get("sandbox") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
            String filesystem = sandbox.get("filesystem") == null ? "workspace" : String.valueOf(sandbox.get("filesystem"));
            String network = sandbox.get("network") == null ? "denied" : String.valueOf(sandbox.get("network"));
            Map<String, Object> env = config.get("env") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
            Sandbox.ProcessLaunch launch = supervisor.prepareLaunch(command, args, cwd, env, filesystem, network,
                    stringList(sandbox.get("readable_roots")), stringList(sandbox.get("writable_roots")),
                    stringList(sandbox.get("allowed_domains")));
            this.profilePath = launch.profilePath;
            try {
                ProcessBuilder pb = new ProcessBuilder(launch.command);
                pb.directory(launch.cwd.toFile());
                pb.environment().clear();
                pb.environment().putAll(launch.env);
                process = pb.start();
                stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
                stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
                closed = false;
                Thread reader = new Thread(this::readLoop, "mcp-reader-" + config.get("name"));
                reader.setDaemon(true);
                reader.start();
                startedAt = Util.now();
                Map<String, Object> initParams = new LinkedHashMap<>();
                initParams.put("protocolVersion", "2025-03-26");
                initParams.put("capabilities", new LinkedHashMap<>());
                Map<String, Object> clientInfo = new LinkedHashMap<>();
                clientInfo.put("name", "ovi_agent");
                clientInfo.put("version", "0.1.0");
                initParams.put("clientInfo", clientInfo);
                request("initialize", initParams);
                notify("notifications/initialized", new LinkedHashMap<>());
                refreshTools();
            } catch (RuntimeException e) {
                close();
                throw e;
            } catch (Exception e) {
                close();
                throw new RuntimeException(e);
            }
        }

        public void close() {
            closed = true;
            for (java.util.concurrent.CompletableFuture<Map<String, Object>> future : pending.values()) {
                future.completeExceptionally(new RuntimeException("MCP server closed"));
            }
            pending.clear();
            if (process != null && process.isAlive()) {
                process.destroy();
                try {
                    if (!process.waitFor(3, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    process.destroyForcibly();
                }
            }
            process = null;
            stdin = null;
            stdout = null;
            if (profilePath != null) {
                try {
                    java.nio.file.Files.deleteIfExists(profilePath);
                } catch (IOException ignored) {
                }
                profilePath = null;
            }
        }

        public void refreshTools() {
            Map<String, Object> result = request("tools/list", new LinkedHashMap<>());
            List<Map<String, Object>> list = new ArrayList<>();
            if (result.get("tools") instanceof List<?> l) {
                for (Object o : l) if (o instanceof Map<?, ?> m) list.add(Json.toMap(m));
            }
            this.tools = list;
        }

        public void notify(String method, Map<String, Object> params) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("jsonrpc", "2.0");
            payload.put("method", method);
            payload.put("params", params);
            write(payload);
        }

        public Map<String, Object> request(String method, Map<String, Object> params) {
            if (process == null || stdin == null) throw new RuntimeException("MCP process is not running");
            // Keep one request in flight per process; the reader loop matches its response to the pending request ID.
            synchronized (lock) {
                sequence += 1;
                int requestId = sequence;
                java.util.concurrent.CompletableFuture<Map<String, Object>> future = new java.util.concurrent.CompletableFuture<>();
                pending.put(requestId, future);
                try {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("jsonrpc", "2.0");
                    payload.put("id", requestId);
                    payload.put("method", method);
                    payload.put("params", params);
                    write(payload);
                    double timeout = 60;
                    Object configured = config.get("call_timeout_seconds");
                    if (configured instanceof Number n) timeout = n.doubleValue();
                    Map<String, Object> response = future.get((long) (timeout * 1000), TimeUnit.MILLISECONDS);
                    lastCallAt = Util.now();
                    return response;
                } catch (TimeoutException e) {
                    throw new RuntimeException("MCP request timed out");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("MCP request interrupted");
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable cause = e.getCause();
                    throw cause instanceof RuntimeException re ? re : new RuntimeException(cause);
                } finally {
                    pending.remove(requestId);
                }
            }
        }

        private void readLoop() {
            try {
                String line;
                while (!closed && (line = stdout.readLine()) != null) {
                    JsonNode response;
                    try {
                        response = Json.MAPPER.readTree(line);
                    } catch (Exception e) {
                        continue;
                    }
                    if ("notifications/tools/list_changed".equals(response.path("method").asText(""))) {
                        // Refresh outside the reader loop so its own response can be read.
                        executor.submit(() -> {
                            try {
                                refreshTools();
                            } catch (Exception ignored) {
                            }
                        });
                        continue;
                    }
                    JsonNode idNode = response.get("id");
                    if (idNode == null || idNode.isNull()) continue;
                    int requestId = idNode.asInt();
                    java.util.concurrent.CompletableFuture<Map<String, Object>> future = pending.get(requestId);
                    if (future == null || future.isDone()) continue;
                    if (response.has("error")) {
                        future.completeExceptionally(new RuntimeException(
                                response.path("error").path("message").asText("MCP error")));
                    } else {
                        future.complete(Json.toMap(response.get("result")));
                    }
                }
                if (!closed) throw new RuntimeException("MCP server exited");
            } catch (IOException e) {
                if (!closed) failAll(e);
            } catch (RuntimeException e) {
                if (!closed) failAll(e);
            }
        }

        private void failAll(Throwable exc) {
            error = exc.getMessage();
            for (java.util.concurrent.CompletableFuture<Map<String, Object>> future : pending.values()) {
                future.completeExceptionally(exc);
            }
        }

        public void restart() {
            restartCount += 1;
            close();
            start();
        }

        private void write(Map<String, Object> payload) {
            if (process == null || stdin == null) throw new RuntimeException("MCP process is not running");
            try {
                stdin.write(Json.dumps(payload));
                stdin.write("\n");
                stdin.flush();
            } catch (IOException e) {
                throw new RuntimeException("MCP write failed: " + e.getMessage());
            }
        }
    }

    public final Map<String, McpProcess> servers = new ConcurrentHashMap<>();
    public final Sandbox supervisor;

    public McpManager(Path workspace) {
        this.supervisor = new Sandbox(workspace == null ? Path.of(".").toAbsolutePath().normalize() : workspace);
    }

    public void start(List<Map<String, Object>> configs) {
        if (configs == null) return;
        for (Map<String, Object> config : configs) {
            if (!Boolean.TRUE.equals(config.getOrDefault("enabled", true))) continue;
            McpProcess server = new McpProcess(config, supervisor);
            servers.put(String.valueOf(config.get("name")), server);
            try {
                double timeout = config.get("startup_timeout_seconds") instanceof Number n ? n.doubleValue() : 20;
                Future<?> task = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "mcp-start");
                    t.setDaemon(true);
                    return t;
                }).submit(server::start);
                try {
                    task.get((long) (timeout * 1000), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    task.cancel(true);
                    server.error = "MCP server startup timed out";
                }
            } catch (Exception e) {
                server.error = e.getMessage();
            }
        }
    }

    public void close() {
        for (McpProcess server : servers.values()) {
            try {
                server.close();
            } catch (Exception ignored) {
            }
        }
    }

    public List<Map<String, Object>> toolDefinitions() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map.Entry<String, McpProcess> e : servers.entrySet()) {
            McpProcess server = e.getValue();
            if (server.error != null) continue;
            for (Map<String, Object> tool : server.tools) {
                Map<String, Object> fn = new LinkedHashMap<>();
                fn.put("name", "mcp__" + e.getKey() + "__" + tool.get("name"));
                fn.put("description", tool.get("description") == null ? "MCP tool " + tool.get("name") : tool.get("description"));
                fn.put("parameters", tool.get("inputSchema") == null ? Map.of("type", "object") : tool.get("inputSchema"));
                Map<String, Object> def = new LinkedHashMap<>();
                def.put("type", "function");
                def.put("function", fn);
                result.add(def);
            }
        }
        return result;
    }

    public String call(String compoundName, Map<String, Object> arguments) {
        String[] parts = compoundName.split("__", 3);
        String serverName = parts.length > 1 ? parts[1] : "";
        String toolName = parts.length > 2 ? parts[2] : "";
        McpProcess server = servers.get(serverName);
        if (server == null || server.error != null) {
            throw new RuntimeException("MCP server '" + serverName + "' is unavailable");
        }
        Map<String, Object> result;
        try {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", toolName);
            params.put("arguments", arguments);
            result = server.request("tools/call", params);
        } catch (Exception firstError) {
            try {
                server.restart();
            } catch (Exception restartError) {
                server.error = restartError.getMessage();
            }
            throw new RuntimeException(
                    "MCP call outcome is uncertain; server restarted without repeating the call: " + firstError.getMessage(), firstError);
        }
        // Keep the MCP envelope: images, resources, structured data and tool-level
        // errors are meaningful and must not be flattened into an ambiguous string.
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("content", result.getOrDefault("content", new ArrayList<>()));
        envelope.put("structuredContent", result.get("structuredContent"));
        envelope.put("isError", Boolean.TRUE.equals(result.get("isError")));
        return Json.dumps(envelope);
    }

    public String permission(String compoundName) {
        String[] parts = compoundName.split("__", 3);
        String serverName = parts.length > 1 ? parts[1] : "";
        McpProcess server = servers.get(serverName);
        if (server == null) return "forbidden";
        String configured = server.config.get("permission") == null ? "human_approval" : String.valueOf(server.config.get("permission"));
        if ("forbidden".equals(configured)) return "forbidden";
        Map<String, Object> sandbox = server.config.get("sandbox") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
        if ("host".equals(sandbox.get("filesystem"))) return "human_approval";
        return configured;
    }

    private static List<String> stringList(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof List<?> l) for (Object o : l) out.add(String.valueOf(o));
        return out;
    }
}
