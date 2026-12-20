package com.oviagent.host.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.core.Sandbox;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 与 Python {@code ovi_agent.computer} 对齐：Swift helper 子进程、文件锁租约、session/observation 校验。 */
public class ComputerClient {

    public static class ComputerBusyError extends RuntimeException {
        public ComputerBusyError(String message) {
            super(message);
        }
    }

    public static class ComputerSession {
        public String sessionId;
        public String runId;
        public String createdAt;
        public String observationId;

        public ComputerSession(String sessionId, String runId, String createdAt) {
            this.sessionId = sessionId;
            this.runId = runId;
            this.createdAt = createdAt;
        }
    }

    private final OviAgentProperties settings;
    private final Consumer<Map<String, Object>> sink;
    private Process process;
    private BufferedWriter stdin;
    private BufferedReader stdout;
    private int sequence = 0;
    private final Object lock = new Object();
    public final Path helperPath;
    public volatile String error;
    private ComputerSession session;
    private FileChannel leaseChannel;
    private FileLock leaseLock;
    private final Path leasePath;

    public ComputerClient(OviAgentProperties settings, Consumer<Map<String, Object>> sink) {
        this.settings = settings;
        this.sink = sink;
        String configured = System.getenv("OVI_AGENT_COMPUTER_HELPER");
        Path defaultPath = Path.of("..", "native", "macos-computer-helper", ".build", "release", "ovi-agent-computer-helper")
                .toAbsolutePath().normalize();
        this.helperPath = configured != null && !configured.isBlank()
                ? Path.of(configured.trim()).toAbsolutePath().normalize() : defaultPath;
        this.leasePath = settings.getDataDir().resolve("computer.lock");
    }

    public void start() {
        if (!settings.isComputerEnabled() || !Sandbox.isDarwin()) return;
        if (!Files.isRegularFile(helperPath)) {
            error = "Helper not found: " + helperPath;
            return;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder(helperPath.toString());
            process = pb.start();
            stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            request("status", new LinkedHashMap<>());
        } catch (Exception e) {
            error = e.getMessage();
        }
    }

    public void close() {
        if (session != null) endRun(session.runId);
        if (process != null && process.isAlive()) {
            process.destroy();
            try {
                if (!process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) process.destroyForcibly();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
            }
        }
    }

    private synchronized ComputerSession acquireLease(String runId) {
        // 文件锁保证不同 Run 或进程不会同时控制同一台电脑。
        if (session != null) {
            if (!session.runId.equals(runId)) throw new ComputerBusyError("computer is controlled by another run");
            return session;
        }
        try {
            if (leasePath.getParent() != null) Files.createDirectories(leasePath.getParent());
            leaseChannel = FileChannel.open(leasePath, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                leaseLock = leaseChannel.tryLock();
            } catch (OverlappingFileLockException e) {
                leaseLock = null;
            }
            if (leaseLock == null) {
                leaseChannel.close();
                leaseChannel = null;
                throw new ComputerBusyError("computer is controlled by another host");
            }
            ComputerSession created = new ComputerSession(Util.uid(), runId, Util.now());
            String leaseInfo = "pid=" + ProcessHandle.current().pid() + "\nrun_id=" + runId + "\nsession_id=" + created.sessionId + "\n";
            leaseChannel.truncate(0);
            leaseChannel.write(java.nio.ByteBuffer.wrap(leaseInfo.getBytes(StandardCharsets.UTF_8)));
            leaseChannel.force(true);
            session = created;
            return created;
        } catch (IOException e) {
            throw new ComputerBusyError("computer is controlled by another host");
        }
    }

    public void endRun(String runId) {
        ComputerSession current = session;
        if (current == null || !current.runId.equals(runId)) return;
        if (process != null && process.isAlive()) {
            try {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("session_id", current.sessionId);
                request("end_session", params);
            } catch (Exception ignored) {
            }
        }
        session = null;
        try {
            if (leaseLock != null) leaseLock.release();
        } catch (IOException ignored) {
        }
        try {
            if (leaseChannel != null) leaseChannel.close();
        } catch (IOException ignored) {
        }
        leaseLock = null;
        leaseChannel = null;
    }

    public Map<String, Object> request(String method, Map<String, Object> params) {
        if (process == null || stdin == null || stdout == null) {
            throw new RuntimeException(error != null ? error : "Computer helper is unavailable");
        }
        synchronized (lock) {
            try {
                sequence += 1;
                int requestId = sequence;
                Map<String, Object> message = new LinkedHashMap<>();
                message.put("id", requestId);
                message.put("method", method);
                message.put("params", params);
                stdin.write(Json.dumps(message));
                stdin.write("\n");
                stdin.flush();
                while (true) {
                    String line = stdout.readLine();
                    if (line == null) throw new RuntimeException("Computer helper exited");
                    JsonNode response = Json.MAPPER.readTree(line);
                    if (!response.has("id") || response.get("id").asInt() != requestId) continue;
                    if (response.has("error") && !response.get("error").isNull()) {
                        throw new RuntimeException(response.path("error").path("message").asText("Computer helper error"));
                    }
                    return Json.toMap(response.get("result"));
                }
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new RuntimeException("Computer helper error: " + e.getMessage());
            }
        }
    }

    public Map<String, Object> status() {
        Map<String, Object> base = new LinkedHashMap<>();
        base.put("enabled", settings.isComputerEnabled());
        base.put("available", false);
        base.put("platform", Sandbox.platform());
        base.put("runtime", null);
        base.put("reason", null);
        base.put("helper_path", helperPath.toString());
        Map<String, Object> permissions = new LinkedHashMap<>();
        permissions.put("accessibility", "unknown");
        permissions.put("screen_recording", "unknown");
        base.put("permissions", permissions);
        base.put("lease", null);
        if (!Sandbox.isDarwin()) {
            base.put("reason", "Computer Runtime requires macOS");
            return base;
        }
        if (!settings.isComputerEnabled()) {
            base.put("reason", "OVI_AGENT_COMPUTER_ENABLED is false");
            return base;
        }
        if (error != null) {
            base.put("reason", error);
            return base;
        }
        try {
            Map<String, Object> helper = request("status", new LinkedHashMap<>());
            base.putAll(helper);
            base.put("available", true);
            base.put("runtime", "macos-helper");
            base.put("reason", null);
        } catch (RuntimeException e) {
            base.put("reason", e.getMessage());
        }
        Map<String, Object> lease = new LinkedHashMap<>();
        if (session != null) {
            lease.put("busy", true);
            lease.put("owner_run_id", session.runId);
            lease.put("session_id", session.sessionId);
            lease.put("acquired_at", session.createdAt);
        } else {
            lease.put("busy", false);
            lease.put("owner_run_id", null);
            lease.put("session_id", null);
        }
        base.put("lease", lease);
        return base;
    }

    public Map<String, Object> permission(String name) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("permission", name);
        request("request_permission", params);
        return status();
    }

    public String tool(String runId, String name, Map<String, Object> arguments) {
        String method = name.startsWith("computer_") ? name.substring("computer_".length()) : name;
        boolean newSession = session == null;
        ComputerSession current = acquireLease(runId);
        if (process != null && newSession) {
            try {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("session_id", current.sessionId);
                request("begin_session", params);
            } catch (Exception e) {
                endRun(runId);
                throw new RuntimeException(e.getMessage());
            }
        }
        Object suppliedSession = arguments.get("session_id");
        if (process != null && !"observe".equals(method) && suppliedSession != null
                && !current.sessionId.equals(String.valueOf(suppliedSession))) {
            throw new RuntimeException("session_mismatch: stale computer session");
        }
        if (!List.of("observe", "open_app", "focus_app").contains(method)) {
            Object supplied = arguments.get("observation_id");
            if (supplied == null || !String.valueOf(supplied).equals(current.observationId)) {
                throw new RuntimeException("stale_observation: observe again before acting");
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>(arguments);
        payload.put("session_id", current.sessionId);
        if ("observe".equals(method)) {
            String observationId = Util.uid();
            Path screenshotPath = settings.getDataDir().resolve("screenshots").resolve(observationId + ".png");
            payload.put("screenshot_path", screenshotPath.toString());
            Map<String, Object> result = request("observe", payload);
            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("id", observationId);
            observation.put("session_id", current.sessionId);
            observation.put("created_at", Util.now());
            observation.putAll(result);
            observation.put("screenshot_ref", Files.isRegularFile(screenshotPath) ? observationId : null);
            current.observationId = observationId;
            Map<String, Object> stored = new LinkedHashMap<>();
            stored.put("run_id", runId);
            stored.put("event_time", Util.now());
            stored.put("observation", observation);
            sink.accept(stored);
            return Json.dumps(observation);
        }
        Map<String, Object> result = request(method, payload);
        current.observationId = null;
        result.putIfAbsent("delivery_status", "delivered");
        result.putIfAbsent("verification_status", "pending");
        result.putIfAbsent("requires_fresh_observation", true);
        return Json.dumps(result);
    }

    public List<Map<String, Object>> toolDefinitions() {
        if (!settings.isComputerEnabled() || !Sandbox.isDarwin() || error != null) return List.of();
        List<Map<String, Object>> result = new ArrayList<>();
        result.add(def("computer_observe", "Observe the active macOS app, windows, elements and screenshot.",
                props("empty"), List.of()));
        result.add(def("computer_click", "Click an element reference from the latest observation, or a desktop point.",
                props("element_ref", prop("string"), "x", prop("number"), "y", prop("number"),
                        "observation_id", prop("string")), List.of("observation_id")));
        result.add(def("computer_type", "Type text into the focused element.",
                props("text", prop("string"), "observation_id", prop("string")), List.of("text", "observation_id")));
        result.add(def("computer_key", "Press a named macOS key.",
                props("key", prop("string"), "observation_id", prop("string")), List.of("key", "observation_id")));
        result.add(def("computer_scroll", "Scroll the macOS desktop.",
                props("delta_x", prop("number"), "delta_y", prop("number"), "observation_id", prop("string")),
                List.of("delta_y", "observation_id")));
        result.add(def("computer_open_app", "Launch or activate a macOS application.",
                props("app", prop("string")), List.of("app")));
        result.add(def("computer_focus_app", "Bring a macOS application to the front.",
                props("app", prop("string")), List.of("app")));
        result.add(def("computer_focus_window", "Focus a window reference from the latest observation.",
                props("window_ref", prop("string"), "observation_id", prop("string")), List.of("window_ref", "observation_id")));
        return result;
    }

    private static Map<String, Object> props(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if ("empty".equals(kv[i])) continue;
            out.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return out;
    }

    private static Map<String, Object> prop(String type) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        return p;
    }

    private static Map<String, Object> def(String name, String description, Map<String, Object> properties, List<String> required) {
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", name);
        fn.put("description", description);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("type", "object");
        params.put("properties", properties);
        params.put("required", required);
        fn.put("parameters", params);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "function");
        out.put("function", fn);
        return out;
    }
}
