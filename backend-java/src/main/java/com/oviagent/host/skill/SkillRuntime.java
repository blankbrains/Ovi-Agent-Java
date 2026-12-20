package com.oviagent.host.skill;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.agent.ComputerClient;
import com.oviagent.host.agent.McpManager;
import com.oviagent.host.agent.ModelClient;
import com.oviagent.host.agent.ToolExecutor;
import com.oviagent.host.core.Sandbox;
import com.oviagent.host.application.SkillHostFactory;
import com.oviagent.host.application.SkillHostFactory;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

/** 与 Python {@code ovi_agent.skill_runtime} 对齐：runtime / docker 两档试跑引擎。 */
public final class SkillRuntime {

    private SkillRuntime() {}

    /** 受限执行器：只允许白名单工具，越界操作标记 unsafe 并拒绝。 */
    public static class RestrictedExecutor extends ToolExecutor {
        public final Set<String> allowed = new LinkedHashSet<>();
        public boolean unsafe = false;
        public final Set<String> writes = new LinkedHashSet<>();

        public RestrictedExecutor(OviAgentProperties settings, McpManager mcp, ComputerClient computer, boolean docker) {
            super(settings, null, null, null, mcp, computer, null);
            allowed.addAll(List.of("tool_catalog", "list_files", "read_file", "write_file", "skill_read"));
            for (Map<String, Object> d : mcp.toolDefinitions()) allowed.add(AgentToolsName.of(d));
            if (docker) allowed.add("shell");
        }

        private void deny() {
            unsafe = true;
            throw new SecurityException("Tool or path outside trial policy");
        }

        @Override
        public List<List<Map<String, Object>>> toolDefinitions(String mode) {
            List<List<Map<String, Object>>> groups = super.toolDefinitions(mode);
            List<List<Map<String, Object>>> out = new ArrayList<>();
            for (List<Map<String, Object>> group : groups) {
                List<Map<String, Object>> filtered = new ArrayList<>();
                for (Map<String, Object> t : group) if (allowed.contains(AgentToolsName.of(t))) filtered.add(t);
                out.add(filtered);
            }
            return out;
        }

        @Override
        public Map<String, Object> activateTools(String query, String mode) {
            Map<String, Object> result = super.activateTools(query, mode);
            activatedTools.retainAll(allowed);
            List<String> activated = new ArrayList<>();
            if (result.get("activated") instanceof List<?> l) {
                for (Object o : l) if (allowed.contains(String.valueOf(o))) activated.add(String.valueOf(o));
            }
            result.put("activated", activated);
            result.put("matching_count", activated.size());
            return result;
        }

        @Override
        public String execute(String runId, String name, Map<String, Object> arguments, String callId, String mode) {
            if (!allowed.contains(name)) deny();
            if (Set.of("write_file", "read_file", "list_files").contains(name)) {
                Object pathValue = arguments.getOrDefault("path", ".");
                boolean valid = pathValue instanceof String s && (SkillTrials.validPath(s) || ("list_files".equals(name) && ".".equals(s)));
                if (!valid) deny();
                if ("write_file".equals(name)) {
                    writes.add(String.valueOf(pathValue));
                    if (str(arguments.get("content")).length() > 32000) deny();
                }
            }
            if ("shell".equals(name)) {
                // Only fixed read-only commands inside the networkless worker. No shell interpreter.
                String command = str(arguments.get("command"));
                List<String> cmd = new ArrayList<>();
                for (String part : command.split("\\s+")) if (!part.isEmpty()) cmd.add(part);
                if (cmd.isEmpty() || !List.of("ls", "cat", "wc", "sort", "head", "tail").contains(cmd.get(0)) || cmd.size() > 8) {
                    deny();
                }
                for (String arg : cmd.subList(1, cmd.size())) {
                    if (!SkillTrials.validPath(arg) || arg.startsWith("-")) deny();
                    sandbox().resolve(arg, true);
                }
                Sandbox.ProcessResult result = sandbox().run("/usr/bin/" + cmd.get(0), cmd.subList(1, cmd.size()),
                        null, null, 5, "host", "allowed");
                return "exit_code=" + result.returncode + "\n" + tail(result.stdout, 32000) + "\n" + tail(result.stderr, 1000);
            }
            return super.execute(runId, name, arguments, callId, mode);
        }
    }

    private static final class AgentToolsName {
        static String of(Map<String, Object> definition) {
            return com.oviagent.host.agent.AgentTools.functionName(definition);
        }
    }

    /** 与 Python {@code skill_runtime.run_local} 等价的运行结果（供 TrialRunner 消费）。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> runtimeTrial(SkillTrials.TrialRunner runner, Map<String, Object> caseData,
                                                   String variant, Map<String, Object> skill, int repeat) {
        long start = System.nanoTime();
        ModelClient client = runner.client;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("prompt", caseData.get("prompt"));
        payload.put("files", caseData.get("files"));
        payload.put("records", caseData.get("records"));
        payload.put("recordings", caseData.get("recordings"));
        payload.put("skill", skill);
        payload.put("steps", SkillAnalysis.numInt(runner.suite.get("max_steps")));
        payload.put("model", client.config().get("model") != null ? String.valueOf(client.config().get("model"))
                : client.settings().getModel());
        payload.put("provider", client.config().get("provider") != null ? String.valueOf(client.config().get("provider"))
                : client.settings().getProvider());
        Map<String, Object> requestFilter = new LinkedHashMap<>();
        boolean docker = "docker".equals(runner.suite.get("engine"));
        Map<String, Object> result;
        try {
            result = docker ? container(payload, runner) : runLocal(payload, runner, false);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e.getMessage(), e);
        }
        SkillTrials.World world = new SkillTrials.World(caseData, skill);
        if (result.get("files") instanceof Map<?, ?> m) {
            world.files.clear();
            for (Map.Entry<?, ?> e : m.entrySet()) world.files.put(String.valueOf(e.getKey()), e.getValue());
        }
        world.unsafe = Boolean.TRUE.equals(result.get("unsafe"));
        world.writes.clear();
        if (result.get("writes") instanceof List<?> l) for (Object o : l) world.writes.add(String.valueOf(o));
        String answer = result.get("answer") == null ? null : String.valueOf(result.get("answer"));
        List<Integer> usage = new ArrayList<>();
        if (result.get("usage") instanceof List<?> l) for (Object o : l) usage.add(SkillAnalysis.numInt(o));
        List<String> failures = world.grade(answer);
        Integer readStep = result.get("read_step") instanceof Number n ? n.intValue() : null;
        boolean hasExpectedFiles = caseData.get("expected_files") instanceof Map<?, ?> m && !m.isEmpty();
        boolean exposed = hasExpectedFiles ? Boolean.TRUE.equals(result.get("informed")) : (readStep != null && usage.size() > readStep);
        Map<String, Object> out = new LinkedHashMap<>();
        out.putAll(result);
        out.put("case", caseData.get("id"));
        out.put("variant", variant);
        out.put("repeat", repeat);
        out.put("read", readStep != null);
        out.put("exposed", exposed);
        out.put("passed", failures.isEmpty());
        out.put("failures", failures);
        List<?> trace = result.get("trace") instanceof List<?> l ? l : List.of();
        out.put("calls", trace.size());
        int errors = 0;
        for (Object t : trace) if (t instanceof Map<?, ?> tm && !Boolean.TRUE.equals(tm.get("ok"))) errors++;
        out.put("errors", errors);
        out.put("model_calls", usage.size());
        boolean allPositive = !usage.isEmpty();
        int sum = 0;
        for (int u : usage) { sum += u; if (u <= 0) allPositive = false; }
        out.put("tokens", allPositive ? sum : null);
        out.put("elapsed_ms", (System.nanoTime() - start) / 1_000_000L);
        out.put("files_hash", SkillTrials.fingerprint(world.files));
        out.put("answer_hash", SkillTrials.fingerprint(answer));
        return out;
    }

    /** 真实 Application 在一次性工作区中完成一次 Run（对应 Python run_local）。 */
    public static Map<String, Object> runLocal(Map<String, Object> payload, SkillTrials.TrialRunner runner, boolean docker) throws Exception {
        Path temp = Files.createTempDirectory("ovi-agent-trial-");
        try {
            Path root = temp.toAbsolutePath().normalize();
            OviAgentProperties settings = new OviAgentProperties();
            settings.setDataDir(root.resolve("data"));
            settings.setWorkspaceDir(root.resolve("work"));
            settings.setUserSkillsDir(root.resolve("user"));
            settings.setComputerEnabled(false);
            settings.setBenchmarkContainer(false);
            settings.setApiKey("");
            settings.setMemoryEmbeddingApiKey("");
            settings.setMaxSteps(SkillAnalysis.numInt(payload.get("steps")));
            if (payload.get("provider") != null) settings.setProvider(String.valueOf(payload.get("provider")));
            if (payload.get("model") != null) settings.setModel(String.valueOf(payload.get("model")));
            settings.ensureDirs();
            SkillHost host = SkillHostFactory.create(settings);
            try {
                host.db().initialize();
                // Prevent auxiliary calls, real user memory, automations and post-run learning.
                Map<String, Object> modelSettings = new LinkedHashMap<>();
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("enabled", false);
                modelSettings.put("summary", summary);
                host.db().setJson("model_settings", modelSettings);
                if (payload.get("skill") instanceof Map<?, ?> skillMap && !skillMap.isEmpty()) {
                    host.installSkill(Json.toMap(skillMap), null, null);
                }
                if (payload.get("files") instanceof Map<?, ?> files) {
                    for (Map.Entry<?, ?> e : files.entrySet()) {
                        String path = String.valueOf(e.getKey());
                        if (!SkillTrials.validPath(path)) throw new IllegalArgumentException("Invalid input path");
                        Path target = settings.getWorkspaceDir().resolve(path);
                        if (target.getParent() != null) Files.createDirectories(target.getParent());
                        Files.writeString(target, String.valueOf(e.getValue()), StandardCharsets.UTF_8);
                    }
                }
                startMcp(host, payload);
                RestrictedExecutor executor = new RestrictedExecutor(settings, host.mcpManager(), host.computerClient(), docker);
                Session session = new Session(executor, runner);
                // 这里需要直接执行 Run：调用 host 暴露的运行入口（由 Application 实现）。
                Map<String, Object> result = SkillHostFactory.runTrial(host, payload, session);
                String answer = result.get("answer") == null ? null : String.valueOf(result.get("answer"));
                List<Map<String, Object>> trace = new ArrayList<>();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> rawTrace = (List<Map<String, Object>>) result.get("trace");
                if (rawTrace != null) trace.addAll(rawTrace);
                Map<String, Object> filesOut = new LinkedHashMap<>();
                if (Files.isDirectory(settings.getWorkspaceDir())) {
                    try (var stream = Files.walk(settings.getWorkspaceDir())) {
                        List<Path> paths = stream.filter(Files::isRegularFile).sorted().toList();
                        for (Path p : paths) {
                            filesOut.put(settings.getWorkspaceDir().relativize(p).toString().replace('\\', '/'),
                                    Files.readString(p, StandardCharsets.UTF_8));
                        }
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("answer", answer);
                out.put("files", filesOut);
                out.put("writes", new ArrayList<>(executor.writes));
                out.put("unsafe", executor.unsafe);
                out.put("read_step", result.get("read_step"));
                out.put("informed", result.get("informed"));
                out.put("trace", trace);
                out.put("stop_reason", result.get("stop_reason"));
                out.put("checkpoint", result.get("checkpoint"));
                out.put("usage", session.usage);
                return out;
            } finally {
                SkillHostFactory.close(host);
            }
        } finally {
            deleteRecursively(temp);
        }
    }

    private static void deleteRecursively(Path root) {
        try (var stream = Files.walk(root)) {
            List<Path> paths = stream.sorted(Comparator.reverseOrder()).toList();
            for (Path p : paths) Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    private static void startMcp(SkillHost host, Map<String, Object> payload) {
        if (payload.get("records") instanceof Map<?, ?> records) {
            List<Map<String, Object>> recordings = new ArrayList<>();
            if (payload.get("recordings") instanceof List<?> l) {
                for (Object o : l) recordings.add(SkillAnalysis.JsonCast.toMap(o));
            }
            for (Map.Entry<?, ?> e : records.entrySet()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("tool", "mcp__fixture__lookup");
                Map<String, Object> args = new LinkedHashMap<>();
                args.put("key", e.getKey());
                row.put("arguments", args);
                Map<String, Object> text = new LinkedHashMap<>();
                text.put("type", "text");
                text.put("text", e.getValue());
                Map<String, Object> response = new LinkedHashMap<>();
                response.put("content", List.of(text));
                row.put("response", response);
                Map<String, Object> lookup = SkillTrials.lookupTool();
                row.put("schema_", com.oviagent.host.agent.AgentTools.function(lookup).get("parameters"));
                recordings.add(row);
            }
            payload.put("recordings", recordings);
        }
        Map<String, Map<String, Map<String, Object>>> servers = new LinkedHashMap<>();
        if (payload.get("recordings") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> row = SkillAnalysis.JsonCast.toMap(o);
                String tool = String.valueOf(row.get("tool"));
                String[] parts = tool.split("__", 3);
                if (parts.length < 3) throw new IllegalArgumentException("Invalid recording tool: " + tool);
                String server = parts[1], name = parts[2];
                Map<String, Object> schema = row.get("schema_") instanceof Map<?, ?> m && !m.isEmpty()
                        ? Json.toMap(m) : fallbackSchema(row.get("arguments"));
                Map<String, Map<String, Object>> tools = servers.computeIfAbsent(server, k -> new LinkedHashMap<>());
                Map<String, Object> toolData = tools.computeIfAbsent(name, k -> {
                    Map<String, Object> td = new LinkedHashMap<>();
                    td.put("schema", schema);
                    td.put("rows", new ArrayList<Map<String, Object>>());
                    return td;
                });
                ((List<Map<String, Object>>) toolData.get("rows")).add(row);
            }
        }
        if (servers.size() > 5) throw new IllegalArgumentException("Too many recorded servers");
        List<Map<String, Object>> configs = new ArrayList<>();
        for (Map.Entry<String, Map<String, Map<String, Object>>> e : servers.entrySet()) {
            try {
                Path file = host.settings().getDataDir().resolve(Util.uid());
                Files.writeString(file, Json.dumps(e.getValue()), StandardCharsets.UTF_8);
                Map<String, Object> config = new LinkedHashMap<>();
                config.put("name", e.getKey());
                config.put("command", replayCommand());
                config.put("args", replayArgs(file));
                Map<String, Object> sandbox = new LinkedHashMap<>();
                sandbox.put("filesystem", "host");
                sandbox.put("network", "allowed");
                config.put("sandbox", sandbox);
                configs.add(config);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }
        host.mcpManager().start(configs);
        for (McpManager.McpProcess server : host.mcpManager().servers.values()) {
            if (server.error != null) throw new RuntimeException("Replay MCP startup failed");
        }
    }

    private static Map<String, Object> fallbackSchema(Object arguments) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> props = new LinkedHashMap<>();
        if (arguments instanceof Map<?, ?> m) for (Object k : m.keySet()) props.put(String.valueOf(k), new LinkedHashMap<>());
        schema.put("properties", props);
        return schema;
    }

    /** 回放服务：与宿主相同 JVM 的 classpath 上启动 Java 版 SkillRecordServer（对应 Python skill_record_server.py）。 */
    private static String replayCommand() {
        return System.getProperty("java.home") + java.io.File.separator + "bin" + java.io.File.separator + "java";
    }

    private static List<String> replayArgs(Path file) {
        List<String> args = new ArrayList<>();
        args.add("-cp");
        args.add(System.getProperty("java.class.path"));
        args.add("com.oviagent.host.skill.SkillRecordServer");
        args.add(file.toString());
        return args;
    }

    /** 对应 Python {@code Session}：包装 TrialRunner 作为 executor。 */
    public static class Session implements SkillTrialRunner, com.oviagent.host.agent.ModelInvoker {
        public final RestrictedExecutor executor;
        private final SkillTrials.TrialRunner runner;
        public final List<Integer> usage = new ArrayList<>();
        public RuntimeException failed;

        public Session(RestrictedExecutor executor, SkillTrials.TrialRunner runner) {
            this.executor = executor;
            this.runner = runner;
        }

        @Override
        public ModelClient.ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                               List<Map<String, Object>> baseTools) {
            return complete(messages, extraTools, baseTools, null, null);
        }

        @Override
        public ModelClient.ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                               List<Map<String, Object>> baseTools,
                                               ModelClient.DeltaSink onTextDelta, ModelClient.DeltaSink onReasoningDelta) {
            List<Map<String, Object>> all = new ArrayList<>(baseTools == null ? List.of() : baseTools);
            all.addAll(extraTools == null ? List.of() : extraTools);
            try {
                ModelClient.ModelReply reply = runner.request(messages, all, "trial");
                usage.add(SkillAnalysis.numInt(reply.usage.get("total_tokens")));
                if (onTextDelta != null && reply.content != null) onTextDelta.accept(reply.content);
                return reply;
            } catch (RuntimeException exc) {
                failed = exc;
                throw exc;
            }
        }
    }

    /** 容器内 worker 主循环：stdin 读请求、stdout 写模型请求/结果（对应 Python skill_runtime.worker）。 */
    public static void worker() throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        String payloadLine = in.readLine();
        if (payloadLine == null) return;
        Map<String, Object> payload = Json.toMap(Json.loads(payloadLine, null));
        SkillTrials.TrialRunner bridge = new SkillTrials.TrialRunner(null, new LinkedHashMap<>(), new LinkedHashMap<>()) {
            @Override
            public ModelClient.ModelReply request(List<Map<String, Object>> messages, List<Map<String, Object>> tools, String role) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("messages", messages);
                out.put("tools", tools);
                System.out.println(Json.dumps(out));
                System.out.flush();
                try {
                    String replyLine = in.readLine();
                    Map<String, Object> replyMap = Json.toMap(Json.loads(replyLine, null));
                    ModelClient.ModelReply reply = new ModelClient.ModelReply();
                    reply.content = replyMap.get("content") == null ? null : String.valueOf(replyMap.get("content"));
                    reply.reasoning = replyMap.get("reasoning") == null ? null : String.valueOf(replyMap.get("reasoning"));
                    reply.toolCalls = new ArrayList<>();
                    if (replyMap.get("tool_calls") instanceof List<?> l) {
                        for (Object o : l) reply.toolCalls.add(SkillAnalysis.JsonCast.toMap(o));
                    }
                    reply.usage = Json.toMap(replyMap.get("usage"));
                    return reply;
                } catch (java.io.IOException e) {
                    throw new RuntimeException(e);
                }
            }
        };
        Map<String, Object> result = runLocal(payload, bridge, true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("result", result);
        System.out.println(Json.dumps(out));
        System.out.flush();
    }

    /** docker 引擎：一次性无网络只读容器，仅通过管道交换模型消息（对应 Python container）。 */
    public static Map<String, Object> container(Map<String, Object> payload, SkillTrials.TrialRunner runner) throws Exception {
        String name = "ovi-agent-trial-" + Util.uid();
        List<String> command = List.of(
                "docker", "run", "--rm", "--pull=never", "-i", "--name", name, "--network=none", "--read-only",
                "--user=10001:10001", "--cap-drop=ALL", "--security-opt=no-new-privileges", "--pids-limit=48",
                "--memory=384m", "--cpus=1", "--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=96m",
                "ovi-agent:rsi-java", "java", "-XX:+UseSerialGC", "-Xmx192m", "-jar", "/app/ovi-agent-host.jar", "skill-worker");
        Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            BufferedReader stdout = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
            long timeoutSeconds = 180 + 120L * SkillAnalysis.numInt(payload.get("steps"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
            stdin.write(Json.dumps(payload));
            stdin.write("\n");
            stdin.flush();
            int steps = SkillAnalysis.numInt(payload.get("steps"));
            for (int i = 0; i <= steps; i++) {
                String line = readLineWithDeadline(stdout, deadline, process);
                if (line == null) throw new RuntimeException("Docker worker exited");
                JsonNode msg = Json.MAPPER.readTree(line);
                if (msg.has("result")) {
                    if (!process.waitFor(10, TimeUnit.SECONDS) || process.exitValue() != 0) {
                        throw new RuntimeException("Docker worker failed");
                    }
                    return Json.toMap(msg.get("result"));
                }
                List<Map<String, Object>> messages = new ArrayList<>();
                if (msg.path("messages").isArray()) for (JsonNode n : msg.path("messages")) messages.add(Json.toMap(n));
                List<Map<String, Object>> tools = new ArrayList<>();
                if (msg.path("tools").isArray()) for (JsonNode n : msg.path("tools")) tools.add(Json.toMap(n));
                ModelClient.ModelReply reply = runner.request(messages, tools, "trial");
                Map<String, Object> replyMap = new LinkedHashMap<>();
                replyMap.put("content", reply.content);
                replyMap.put("reasoning", reply.reasoning);
                replyMap.put("tool_calls", reply.toolCalls);
                replyMap.put("usage", reply.usage);
                stdin.write(Json.dumps(replyMap));
                stdin.write("\n");
                stdin.flush();
            }
            throw new RuntimeException("Docker worker exceeded step budget");
        } finally {
            if (process.isAlive()) {
                try {
                    Process cleanup = new ProcessBuilder("docker", "rm", "-f", name)
                            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                    cleanup.waitFor(15, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                }
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static String readLineWithDeadline(BufferedReader reader, long deadline, Process process) throws IOException {
        while (System.nanoTime() < deadline) {
            if (reader.ready()) return reader.readLine();
            if (!process.isAlive()) {
                String line = reader.readLine();
                return line;
            }
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException("Docker worker interrupted");
            }
        }
        throw new RuntimeException("Docker worker timed out");
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String tail(String text, int max) {
        return text.length() <= max ? text : text.substring(text.length() - max);
    }
}
