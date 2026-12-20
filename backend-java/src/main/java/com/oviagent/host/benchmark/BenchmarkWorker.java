package com.oviagent.host.benchmark;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.application.Application;
import com.oviagent.host.server.Hub;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与 Python {@code ovi_agent.benchmark_worker} 对齐：在一次性 Docker 容器内跑一个基准任务
 * （SWE-bench Verified / FeatureBench）。
 */
public final class BenchmarkWorker {

    private BenchmarkWorker() {}

    public static String git(Path cwd, String... args) {
        try {
            List<String> command = new ArrayList<>();
            command.add("git");
            command.addAll(List.of(args));
            Process process = new ProcessBuilder(command).directory(cwd == null ? null : cwd.toFile())
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = process.waitFor();
            if (code != 0) throw new IllegalStateException("git " + String.join(" ", args) + " failed: " + output);
            return output;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException("git failed: " + e.getMessage(), e);
        }
    }

    public static void prepare(Map<String, Object> row, String benchmark, Path workspace) {
        if ("swebench".equals(benchmark)) {
            String repo = String.valueOf(row.get("repo"));
            String commit = String.valueOf(row.get("base_commit"));
            String[] parts = repo.split("/");
            if (parts.length != 2) throw new IllegalArgumentException("Invalid repository name");
            try {
                if (workspace.getParent() != null) Files.createDirectories(workspace.getParent());
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            git(null, "clone", "--quiet", "https://github.com/" + repo + ".git", workspace.toString());
            git(workspace, "checkout", "--quiet", commit);
        } else if ("featurebench".equals(benchmark)) {
            prepareFeaturebench(row, workspace);
        } else {
            throw new IllegalArgumentException(benchmark);
        }
    }

    /** Match the public FeatureBench level 1/2 workspace and masking contract. */
    @SuppressWarnings("unchecked")
    public static void prepareFeaturebench(Map<String, Object> row, Path workspace) {
        try {
            Files.createDirectories(workspace);
            try (var stream = Files.list(workspace)) {
                for (Path item : stream.toList()) {
                    if (Files.isDirectory(item) && !Files.isSymbolicLink(item)) deleteTree(item);
                    else Files.deleteIfExists(item);
                }
            }
            int level = row.get("level") instanceof Number n ? n.intValue() : 1;
            Path source = Path.of("/root/my_repo");
            if (level == 1) {
                if (!Files.isDirectory(source)) throw new IllegalStateException("FeatureBench image is missing /root/my_repo");
                try (var stream = Files.list(source)) {
                    for (Path item : stream.toList()) {
                        if (item.getFileName().toString().startsWith(".")) continue;
                        Path target = workspace.resolve(item.getFileName().toString());
                        if (Files.isDirectory(item) && !Files.isSymbolicLink(item)) copyTree(item, target);
                        else if (Files.isSymbolicLink(item)) Files.createSymbolicLink(target, Files.readSymbolicLink(item));
                        else Files.copy(item, target);
                    }
                }
                deleteTree(source);
                String mask = row.get("patch") == null ? "" : String.valueOf(row.get("patch"));
                if (!mask.isEmpty()) {
                    Process process = new ProcessBuilder("git", "apply", "--whitespace=fix", "-")
                            .directory(workspace.toFile()).redirectErrorStream(true).start();
                    process.getOutputStream().write(mask.getBytes(StandardCharsets.UTF_8));
                    process.getOutputStream().close();
                    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    if (process.waitFor() != 0) throw new IllegalStateException("git apply failed: " + output);
                }
                if (row.get("FAIL_TO_PASS") instanceof List<?> failToPass) {
                    for (Object raw : failToPass) {
                        String value = String.valueOf(raw);
                        String relative = value.startsWith("/testbed/") ? value.substring("/testbed/".length()) : value;
                        Path candidate = workspace.resolve(relative).toAbsolutePath().normalize();
                        if (!candidate.startsWith(workspace.toAbsolutePath().normalize())) {
                            throw new IllegalArgumentException("Test path escapes FeatureBench workspace: " + raw);
                        }
                        Files.deleteIfExists(candidate);
                    }
                }
                try (var stream = Files.walk(workspace)) {
                    for (Path p : stream.toList()) {
                        String name = p.getFileName().toString();
                        if (Files.isDirectory(p) && "__pycache__".equals(name)) deleteTree(p);
                        else if (Files.isRegularFile(p) && (name.endsWith(".pyc") || name.endsWith(".pyo"))) Files.deleteIfExists(p);
                    }
                }
            } else if (level == 2) {
                deleteTree(source);
                Files.writeString(workspace.resolve("README.md"), "put all codes in this folder\n", StandardCharsets.UTF_8);
            } else {
                throw new IllegalArgumentException("Unsupported FeatureBench level: " + level);
            }
            git(workspace, "init", "-q");
            git(workspace, "add", "-A");
            git(workspace, "-c", "user.name=FeatureBench", "-c", "user.email=fb@bench.com",
                    "commit", "-q", "--allow-empty", "-m", "Initial commit for FeatureBench evaluation");
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public static String collectPatch(Path workspace) {
        git(workspace, "add", "-N", "--all");
        return git(workspace, "diff", "--binary", "HEAD", "--", ".");
    }

    public static String taskPrompt(String problemStatement, Path workspace) {
        return "You are implementing a code change in the local repository at " + workspace + ". "
                + "The repository has already been prepared for this task. Work directly on these files.\n"
                + "Use list_files, read_file, shell and write_file. Start by listing the repository and reading "
                + "relevant source files and local contributor/test instructions. Search the local source with "
                + "rg if available, otherwise grep. Reproduce the reported behavior with a focused test or script "
                + "when possible, identify the cause, then implement the smallest justified change. "
                + "Run relevant available tests and inspect git diff before finishing. If dependencies or tests "
                + "are unavailable, report that limitation accurately. Do not invent a successful test result.\n"
                + "Do not search the web, fetch GitHub issues/PRs, consult benchmark solutions, or retrieve patches "
                + "through shell/network commands. Do not edit tests merely to make them pass. "
                + "Your deliverable is the actual change in the working tree, not advice or a proposed patch in chat. "
                + "If no safe change can be made, explain why instead of making an arbitrary edit.\n\n"
                + "Task description:\n" + problemStatement;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> run(Map<String, Object> row, String benchmark) {
        Path workspace = Path.of(System.getenv().getOrDefault("OVI_AGENT_WORKSPACE_DIR", "/tmp/ovi-agent-workspace"))
                .toAbsolutePath().normalize();
        prepare(row, benchmark, workspace);
        OviAgentProperties settings = new OviAgentProperties();
        settings.setWorkspaceDir(workspace);
        settings.setDataDir(Path.of(System.getenv().getOrDefault("OVI_AGENT_DATA_DIR", "/tmp/ovi-agent-data")).toAbsolutePath().normalize());
        settings.ensureDirs();
        Application app = new Application(settings, new Hub());
        app.start();
        String error = null;
        try {
            Map<String, Object> conversation = Json.toMap(Json.toMap(app.call("conversation.create",
                    mapOf("title", String.valueOf(row.get("instance_id"))))).get("conversation"));
            String prompt = taskPrompt(String.valueOf(row.get("problem_statement")), workspace);
            Map<String, Object> result = Json.toMap(app.call("conversation.send",
                    mapOf("conversation_id", conversation.get("id"), "content", prompt)));
            Map<String, Object> inner = Json.toMap(result.get("result"));
            Object stopReason = inner.get("stop_reason");
            if (stopReason != null && !"completed".equals(String.valueOf(stopReason))) {
                error = String.valueOf(stopReason);
            }
        } catch (Exception e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            app.close();
        }
        String patch = collectPatch(workspace);
        if (patch.strip().isEmpty() && error == null) {
            error = "empty_patch: agent finished without modifying the repository";
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("instance_id", row.get("instance_id"));
        output.put("model_patch", patch);
        if ("swebench".equals(benchmark)) {
            output.put("model_name_or_path", "Ovi-Agent/" + settings.getModel());
        } else {
            output.put("agent", "ovi_agent");
            output.put("model", settings.getModel());
            output.put("n_attempt", 1);
            output.put("task_metadata", new LinkedHashMap<>());
            output.put("success", error == null);
            output.put("error", error);
            output.put("agent_exit_status", error == null ? "completed" : "failed");
        }
        if (error != null) System.err.println(error);
        return output;
    }

    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("OVI_AGENT_BENCHMARK_CONTAINER"))) {
            System.err.println("benchmark worker requires a disposable benchmark container");
            System.exit(1);
        }
        String input = new String(System.in.readAllBytes(), StandardCharsets.UTF_8);
        Map<String, Object> payload = Json.toMap(Json.loads(input, null));
        Map<String, Object> result = run(Json.toMap(payload.get("row")), String.valueOf(payload.get("benchmark")));
        System.out.println("OVI_AGENT_BENCH_RESULT=" + Json.dumps(result));
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) return;
        try (var stream = Files.walk(root)) {
            for (Path p : stream.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (var stream = Files.walk(source)) {
            for (Path p : stream.toList()) {
                Path dest = target.resolve(source.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(dest);
                else {
                    if (dest.getParent() != null) Files.createDirectories(dest.getParent());
                    Files.copy(p, dest);
                }
            }
        }
    }
}
