package com.oviagent.host;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.ArrayList;
import java.util.List;

@SpringBootApplication
public class OviAgentApplication {

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && ("chat".equals(args[0]) || "serve".equals(args[0]) || "skill-worker".equals(args[0]))) {
            Cli.main(args);
            return;
        }
        SpringApplication.run(OviAgentApplication.class, preprocessArgs(args));
    }

    /** 兼容 Python 版 {@code --host} / {@code --port} 命令行参数，映射为 Spring 的 server 配置。 */
    static String[] preprocessArgs(String[] args) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if ("--host".equals(a) && i + 1 < args.length) {
                out.add("--server.address=" + args[++i]);
            } else if ("--port".equals(a) && i + 1 < args.length) {
                out.add("--server.port=" + args[++i]);
            } else if (a.startsWith("--host=")) {
                out.add("--server.address=" + a.substring("--host=".length()));
            } else if (a.startsWith("--port=")) {
                out.add("--server.port=" + a.substring("--port=".length()));
            } else {
                out.add(a);
            }
        }
        return out.toArray(new String[0]);
    }
}
