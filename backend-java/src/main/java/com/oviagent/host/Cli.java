package com.oviagent.host;

import com.oviagent.host.application.Application;
import com.oviagent.host.server.Hub;
import com.oviagent.host.skill.SkillRuntime;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** 与 Python {@code ovi_agent.cli} 对齐的 CLI 入口：{@code chat} / {@code serve} / {@code skill-worker}。 */
public final class Cli {

    private Cli() {}

    public static void main(String[] args) throws Exception {
        String command = args.length > 0 ? args[0] : "chat";
        switch (command) {
            case "serve" -> org.springframework.boot.SpringApplication.run(OviAgentApplication.class);
            case "skill-worker" -> SkillRuntime.worker();
            case "chat" -> chat();
            default -> {
                System.err.println("usage: ovi-agent [chat|serve|skill-worker]");
                System.exit(2);
            }
        }
    }

    static void chat() throws Exception {
        OviAgentProperties settings = new OviAgentProperties();
        Application app = new Application(settings, new Hub());
        app.start();
        try {
            Map<String, Object> conversation = Json.toMap(Json.toMap(app.call("conversation.create", mapOf("title", "CLI Chat"))).get("conversation"));
            String cid = String.valueOf(conversation.get("id"));
            System.out.println("Ovi-Agent CLI（输入 /quit 退出）");
            BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            while (true) {
                System.out.print("You> ");
                System.out.flush();
                String text = reader.readLine();
                if (text == null) break;
                text = text.strip();
                if ("/quit".equals(text) || "/exit".equals(text)) break;
                if (text.isEmpty()) continue;
                Map<String, Object> result = Json.toMap(app.call("conversation.send", mapOf("conversation_id", cid, "content", text)));
                System.out.println("Ovi-Agent> " + (result.get("content") == null ? "" : result.get("content")));
            }
        } finally {
            app.close();
        }
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    /** 供 SkillRuntime 在 docker worker 模式下复用（stdin/stdout 管道交换）。 */
    public static String version() {
        return Application.VERSION;
    }

    static {
        // 保证 Util 被加载（命令行时间戳格式）
        Util.now();
    }
}
