package com.oviagent.host.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.util.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 与 Python {@code ovi_agent.benchmark} 对齐：SWE-bench Verified / FeatureBench 批量推理入口。
 * Java 版从 HuggingFace datasets-server API 拉取任务行（与 Python datasets.load_dataset 同一数据源）。
 */
public final class Benchmark {

    private Benchmark() {}

    /** 对应 Python docker_command：组装一次性基准容器启动命令（Java 镜像）。 */
    public static List<String> dockerCommand(String benchmark, Map<String, Object> row, String image) {
        String[] envNames = {"OVI_AGENT_PROVIDER", "OVI_AGENT_MODEL", "OVI_AGENT_API_KEY", "OVI_AGENT_BASE_URL",
                "OVI_AGENT_MAX_STEPS", "OVI_AGENT_RUN_WARNING_MODEL_CALLS", "OVI_AGENT_RUN_FINALIZATION_MODEL_CALLS",
                "OVI_AGENT_RUN_HARD_MODEL_CALLS", "OVI_AGENT_RUN_WARNING_TOKENS",
                "OVI_AGENT_RUN_FINALIZATION_TOKENS", "OVI_AGENT_RUN_HARD_TOKENS"};
        List<String> command = new ArrayList<>(List.of(
                "docker", "run", "--rm", "-i", "--platform", "linux/amd64", "--cap-drop", "ALL",
                "--security-opt", "no-new-privileges", "--pids-limit", "512"));
        for (String name : envNames) {
            if (System.getenv(name) != null) {
                command.add("-e");
                command.add(name);
            }
        }
        String maxSteps = System.getenv().getOrDefault("OVI_AGENT_MAX_STEPS", "50");
        String warnCalls = System.getenv().getOrDefault("OVI_AGENT_RUN_WARNING_MODEL_CALLS", "48");
        String finalCalls = System.getenv().getOrDefault("OVI_AGENT_RUN_FINALIZATION_MODEL_CALLS", "56");
        String hardCalls = System.getenv().getOrDefault("OVI_AGENT_RUN_HARD_MODEL_CALLS", "64");
        command.addAll(List.of(
                "-e", "OVI_AGENT_BENCHMARK_CONTAINER=true",
                "-e", "OVI_AGENT_DATA_DIR=/tmp/ovi-agent-data",
                "-e", "OVI_AGENT_MAX_STEPS=" + maxSteps,
                "-e", "OVI_AGENT_RUN_WARNING_MODEL_CALLS=" + warnCalls,
                "-e", "OVI_AGENT_RUN_FINALIZATION_MODEL_CALLS=" + finalCalls,
                "-e", "OVI_AGENT_RUN_HARD_MODEL_CALLS=" + hardCalls));
        if ("swebench".equals(benchmark)) {
            command.addAll(List.of("-e", "OVI_AGENT_WORKSPACE_DIR=/tmp/ovi-agent-workspace", image,
                    "java", "-cp", "/app/ovi-agent-host.jar", "com.oviagent.host.benchmark.BenchmarkWorker"));
        } else {
            Path backend = Path.of(System.getenv().getOrDefault("OVI_AGENT_BACKEND_JAVA_DIR", "/opt/ovi-agent-java"));
            command.addAll(List.of("--mount", "type=bind,src=" + backend + ",dst=/opt/ovi-agent-java,readonly",
                    "-e", "OVI_AGENT_WORKSPACE_DIR=/testbed",
                    "-e", "OVI_AGENT_BACKEND_JAVA_DIR=/opt/ovi-agent-java",
                    "--entrypoint", "bash", String.valueOf(row.get("image_name")), "-lc",
                    "source ~/.bashrc; conda activate testbed 2>/dev/null || true; "
                            + "java -cp /opt/ovi-agent-java/target/ovi-agent-host.jar com.oviagent.host.benchmark.BenchmarkWorker"));
        }
        return command;
    }

    /** 从 HuggingFace datasets-server 拉取任务行（替代 Python datasets 依赖）。 */
    public static List<Map<String, Object>> loadRows(String benchmark, java.util.Set<String> ids, Integer limit) {
        String dataset = "swebench".equals(benchmark) ? "princeton-nlp/SWE-bench_Verified" : "LiberCoders/FeatureBench";
        String config = "swebench".equals(benchmark) ? "default" : "default";
        String split = "swebench".equals(benchmark) ? "test" : "fast";
        String base = "https://datasets-server.huggingface.co/rows?dataset=" + dataset + "&config=" + config
                + "&split=" + split + "&offset=";
        List<Map<String, Object>> rows = new ArrayList<>();
        java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(15)).build();
        int offset = 0;
        final int pageSize = 100;
        try {
            while (true) {
                java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(base + offset + "&length=" + pageSize))
                        .timeout(java.time.Duration.ofSeconds(60)).GET().build();
                java.net.http.HttpResponse<String> response = http.send(request, java.net.http.HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 300) throw new IllegalStateException("datasets-server HTTP " + response.statusCode());
                JsonNode payload = Json.MAPPER.readTree(response.body());
                JsonNode rowsNode = payload.path("rows");
                if (!rowsNode.isArray() || rowsNode.isEmpty()) break;
                for (JsonNode item : rowsNode) {
                    Map<String, Object> row = Json.toMap(item.path("row"));
                    if (!ids.isEmpty() && !ids.contains(String.valueOf(row.get("instance_id")))) continue;
                    rows.add(row);
                    if (limit != null && limit > 0 && rows.size() >= limit) return rows;
                }
                if (rowsNode.size() < pageSize) break;
                offset += pageSize;
            }
        } catch (Exception e) {
            throw new IllegalStateException("Cannot load benchmark rows: " + e.getMessage(), e);
        }
        return rows;
    }

    public static void main(String[] args) throws Exception {
        String benchmark = null;
        Path output = null;
        String image = "ovi-agent:benchmark-java";
        List<String> instanceIds = new ArrayList<>();
        Integer limit = null;
        boolean resume = false;
        int timeout = 3600;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--output" -> output = Path.of(args[++i]);
                case "--image" -> image = args[++i];
                case "--instance-id" -> instanceIds.add(args[++i]);
                case "--limit" -> limit = Integer.parseInt(args[++i]);
                case "--resume" -> resume = true;
                case "--timeout" -> timeout = Integer.parseInt(args[++i]);
                default -> {
                    if (a.startsWith("--output=")) output = Path.of(a.substring(9));
                    else if (a.startsWith("--image=")) image = a.substring(8);
                    else if (a.startsWith("--instance-id=")) instanceIds.add(a.substring(14));
                    else if (a.startsWith("--limit=")) limit = Integer.parseInt(a.substring(8));
                    else if (a.startsWith("--timeout=")) timeout = Integer.parseInt(a.substring(10));
                    else if ("swebench".equals(a) || "featurebench".equals(a)) benchmark = a;
                    else throw new IllegalArgumentException("Unknown argument: " + a);
                }
            }
        }
        if (benchmark == null) throw new IllegalArgumentException("benchmark must be swebench or featurebench");
        if (output == null) throw new IllegalArgumentException("--output is required");
        if (System.getenv("OVI_AGENT_API_KEY") == null) throw new IllegalArgumentException("OVI_AGENT_API_KEY is required");
        if (limit != null && limit < 1) throw new IllegalArgumentException("--limit must be positive");
        List<Map<String, Object>> rows = loadRows(benchmark, new java.util.LinkedHashSet<>(instanceIds), limit);
        if (output.getParent() != null) Files.createDirectories(output.getParent());
        java.util.Set<String> completed = new java.util.HashSet<>();
        if (resume && Files.exists(output)) {
            for (String line : Files.readAllLines(output, StandardCharsets.UTF_8)) {
                if (line.isBlank()) continue;
                completed.add(String.valueOf(Json.toMap(Json.loads(line, null)).get("instance_id")));
            }
        }
        try (BufferedWriter writer = Files.newBufferedWriter(output, StandardCharsets.UTF_8,
                resume ? StandardOpenOption.APPEND : StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            int index = 0;
            for (Map<String, Object> row : rows) {
                index++;
                String taskId = String.valueOf(row.get("instance_id"));
                if (completed.contains(taskId)) continue;
                System.err.printf("[%d/%d] %s%n", index, rows.size(), taskId);
                List<String> command = dockerCommand(benchmark, row, image);
                Map<String, Object> prediction;
                try {
                    Process process = new ProcessBuilder(command).redirectErrorStream(false).start();
                    Map<String, Object> input = new LinkedHashMap<>();
                    input.put("benchmark", benchmark);
                    input.put("row", row);
                    process.getOutputStream().write(Json.dumps(input).getBytes(StandardCharsets.UTF_8));
                    process.getOutputStream().close();
                    String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                    String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
                    if (!process.waitFor(timeout + 300L, TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                        throw new RuntimeException("benchmark container timed out");
                    }
                    String marker = null;
                    String[] lines = stdout.split("\n");
                    for (int i = lines.length - 1; i >= 0; i--) {
                        if (lines[i].startsWith("OVI_AGENT_BENCH_RESULT=")) {
                            marker = lines[i].substring("OVI_AGENT_BENCH_RESULT=".length());
                            break;
                        }
                    }
                    if (process.exitValue() != 0 || marker == null) {
                        String detail = (stderr.isEmpty() ? stdout : stderr);
                        throw new RuntimeException(detail.length() > 3000 ? detail.substring(detail.length() - 3000) : detail);
                    }
                    prediction = Json.toMap(Json.loads(marker, null));
                } catch (RuntimeException e) {
                    System.err.println(taskId + ": " + e.getMessage());
                    prediction = new LinkedHashMap<>();
                    prediction.put("instance_id", taskId);
                    prediction.put("model_patch", "");
                    if ("swebench".equals(benchmark)) {
                        prediction.put("model_name_or_path", "Ovi-Agent");
                    } else {
                        prediction.put("agent", "ovi_agent");
                        prediction.put("model", System.getenv().getOrDefault("OVI_AGENT_MODEL", ""));
                        prediction.put("n_attempt", 1);
                        prediction.put("task_metadata", new LinkedHashMap<>());
                        prediction.put("success", false);
                        prediction.put("error", e.getMessage());
                        prediction.put("agent_exit_status", "failed");
                    }
                }
                writer.write(Json.dumps(prediction));
                writer.newLine();
                writer.flush();
            }
        }
    }
}
