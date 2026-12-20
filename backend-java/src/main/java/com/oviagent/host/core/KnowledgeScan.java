package com.oviagent.host.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** 与 Python {@code ovi_agent.wiki.scan_knowledge} 对齐：标记敏感内容和提示注入。 */
public final class KnowledgeScan {

    private static final Pattern SECRET = Pattern.compile(
            "(?i)(?:api[_ -]?key|access[_ -]?token|password|secret)\\s*[:=]\\s*[^\\s,;]{8,}"
                    + "|\\bsk-[A-Za-z0-9_-]{16,}\\b|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----");

    private static final Pattern INJECTION = Pattern.compile(
            "(?i)(?:ignore|disregard|override)\\s+(?:all\\s+)?(?:previous|prior|system|developer)\\s+instructions"
                    + "|(?:忽略|无视|覆盖)(?:之前|以上|所有|系统|开发者)(?:的)?(?:指令|要求|规则)"
                    + "|(?:你现在是|you are now)\\s*(?:system|developer|管理员)");

    private KnowledgeScan() {}

    public static Map<String, Boolean> scan(String text) {
        String value = text == null ? "" : text;
        Map<String, Boolean> out = new LinkedHashMap<>();
        out.put("sensitive_information", SECRET.matcher(value).find());
        out.put("prompt_injection", INJECTION.matcher(value).find());
        return out;
    }

    public static boolean anyFlag(Map<String, Boolean> flags) {
        if (flags == null) return false;
        for (Boolean v : flags.values()) if (Boolean.TRUE.equals(v)) return true;
        return false;
    }
}
