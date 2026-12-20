package com.oviagent.host.skill;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.util.Json;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 与 Python {@code ovi_agent.skill_record_server} 对齐：固定只读 stdio MCP 回放服务。
 * 无插件导入、无外部 I/O、无命令执行。
 */
public final class SkillRecordServer {

    private SkillRecordServer() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: SkillRecordServer <data.json>");
            System.exit(2);
        }
        Map<String, Object> data = Json.toMap(Json.loads(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8), null));
        BufferedReader in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        BufferedWriter out = new BufferedWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8));
        String line;
        while ((line = in.readLine()) != null) {
            if (line.isBlank()) continue;
            JsonNode msg;
            try {
                msg = Json.MAPPER.readTree(line);
            } catch (Exception e) {
                continue;
            }
            if (!msg.has("id") || msg.get("id").isNull()) continue;
            String method = msg.path("method").asText("");
            JsonNode params = msg.path("params");
            Map<String, Object> result = new LinkedHashMap<>();
            if ("initialize".equals(method)) {
                result.put("protocolVersion", "2025-03-26");
                Map<String, Object> capabilities = new LinkedHashMap<>();
                capabilities.put("tools", new LinkedHashMap<>());
                result.put("capabilities", capabilities);
                Map<String, Object> serverInfo = new LinkedHashMap<>();
                serverInfo.put("name", "replay");
                serverInfo.put("version", "1");
                result.put("serverInfo", serverInfo);
            } else if ("tools/list".equals(method)) {
                List<Map<String, Object>> tools = new ArrayList<>();
                for (Map.Entry<String, Object> e : data.entrySet()) {
                    Map<String, Object> tool = Json.toMap(e.getValue());
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("name", e.getKey());
                    item.put("inputSchema", tool.get("schema"));
                    tools.add(item);
                }
                result.put("tools", tools);
            } else if ("tools/call".equals(method)) {
                String name = params.path("name").asText("");
                Map<String, Object> arguments = Json.toMap(params.get("arguments"));
                Map<String, Object> tool = Json.toMap(data.get(name));
                Object response = null;
                if (tool.get("rows") instanceof List<?> rows) {
                    for (Object r : rows) {
                        Map<String, Object> row = Json.toMap(r);
                        if (arguments.equals(row.get("arguments"))) {
                            response = row.get("response");
                            break;
                        }
                    }
                }
                if (response == null) {
                    Map<String, Object> text = new LinkedHashMap<>();
                    text.put("type", "text");
                    text.put("text", "No recorded match");
                    Map<String, Object> fallback = new LinkedHashMap<>();
                    fallback.put("content", List.of(text));
                    fallback.put("isError", true);
                    response = fallback;
                }
                result = Json.toMap(response);
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("jsonrpc", "2.0");
            payload.put("id", Json.toJava(msg.get("id")));
            payload.put("result", result);
            out.write(Json.dumps(payload));
            out.write("\n");
            out.flush();
        }
    }
}
