package com.oviagent.host.core;

import com.oviagent.host.util.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 与 Python {@code ovi_agent.secrets.SecretStore} 对齐：macOS Keychain / Windows DPAPI 保存凭据。
 *
 * <p>Linux（含 Docker 容器）没有 OS 凭据保护，{@link #get} 仍支持环境变量；
 * {@link #set} 明确报错，{@link #permissionSigningKey} 返回 {@code null} 以禁用持久授权规则，
 * 与 Python 版语义一致。</p>
 */
public class SecretStore {

    public static final String SERVICE = "com.ovi-agent.desktop.model-api-key";
    private static final String SIGNING_ACCOUNT = "__permission_rules_signing_key_v2";

    private final Path path;
    private final SecureRandom random = new SecureRandom();

    public SecretStore(Path settingsDir) {
        this.path = settingsDir.resolve("secrets.json");
    }

    public Path path() {
        return path;
    }

    /** 返回受系统保护的稳定签名密钥；不支持的平台禁用持久授权规则。 */
    public byte[] permissionSigningKey() {
        String platform = Sandbox.platform();
        if (!"darwin".equals(platform) && !"win32".equals(platform)) {
            return null;
        }
        String encoded = get(SIGNING_ACCOUNT, false);
        if (encoded == null || encoded.isEmpty()) {
            byte[] key = new byte[32];
            random.nextBytes(key);
            set(SIGNING_ACCOUNT, Base64.getEncoder().encodeToString(key));
            encoded = get(SIGNING_ACCOUNT, false);
        }
        byte[] key;
        try {
            key = Base64.getDecoder().decode(encoded == null ? "" : encoded.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("permission signing key is invalid");
        }
        if (key.length < 32) {
            throw new IllegalStateException("permission signing key is too short");
        }
        return key;
    }

    public String get(String provider) {
        return get(provider, true);
    }

    public String get(String provider, boolean allowEnvironment) {
        if (allowEnvironment) {
            String env = System.getenv("OVI_AGENT_" + provider.toUpperCase() + "_API_KEY");
            if (env != null && !env.isEmpty()) return env;
        }
        if ("darwin".equals(Sandbox.platform())) {
            try {
                Process p = new ProcessBuilder("/usr/bin/security", "find-generic-password",
                        "-s", SERVICE, "-a", provider, "-w")
                        .redirectErrorStream(true).start();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                return p.waitFor() == 0 ? out : "";
            } catch (Exception e) {
                return "";
            }
        }
        Map<String, Object> data = readSecrets();
        Object value = data.get(provider);
        if ("win32".equals(Sandbox.platform()) && value instanceof Map<?, ?> m && "dpapi".equals(m.get("encoding"))) {
            try {
                return dpapiUnprotect(String.valueOf(m.get("value") == null ? "" : m.get("value")));
            } catch (Exception e) {
                return "";
            }
        }
        return value instanceof String s ? s : "";
    }

    public String source(String provider) {
        String env = System.getenv("OVI_AGENT_" + provider.toUpperCase() + "_API_KEY");
        if (env != null && !env.isEmpty()) return "environment";
        String platform = Sandbox.platform();
        if ("darwin".equals(platform)) {
            return get(provider).isEmpty() ? "none" : "keychain";
        }
        if ("win32".equals(platform)) {
            Map<String, Object> data = readSecrets();
            Object value = data.get(provider);
            if (value instanceof Map<?, ?> m && "dpapi".equals(m.get("encoding"))) return "dpapi";
            return value != null && !String.valueOf(value).isEmpty() ? "legacy_plaintext" : "none";
        }
        return "none";
    }

    public void set(String provider, String secret) {
        String platform = Sandbox.platform();
        if ("darwin".equals(platform)) {
            try {
                Process p = new ProcessBuilder("/usr/bin/security", "add-generic-password", "-U",
                        "-s", SERVICE, "-a", provider, "-w", secret).redirectErrorStream(true).start();
                p.getInputStream().readAllBytes();
                if (p.waitFor() != 0) throw new IllegalStateException("Keychain write failed");
                return;
            } catch (IOException | InterruptedException e) {
                throw new IllegalStateException("Keychain write failed", e);
            }
        }
        if (!"win32".equals(platform)) {
            throw new IllegalStateException("Persistent model API keys require macOS Keychain or Windows DPAPI; use an environment variable");
        }
        Map<String, Object> data = readSecrets();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("encoding", "dpapi");
        try {
            item.put("value", dpapiProtect(secret));
        } catch (Exception e) {
            throw new IllegalStateException("DPAPI protect failed", e);
        }
        data.put(provider, item);
        try {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            Files.writeString(path, Json.dumps(data), StandardCharsets.UTF_8);
            try {
                Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"));
            } catch (Exception ignored) {
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write secrets file", e);
        }
    }

    private Map<String, Object> readSecrets() {
        try {
            if (!Files.isRegularFile(path)) return new LinkedHashMap<>();
            return Json.toMap(Json.loads(Files.readString(path, StandardCharsets.UTF_8), null));
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    // ---- DPAPI（Windows 通过 PowerShell ProtectedData；不可用时明确报错） ----

    private String dpapiProtect(String secret) throws Exception {
        String encoded = Base64.getEncoder().encodeToString(secret.getBytes(StandardCharsets.UTF_8));
        String script = "$b=[Convert]::FromBase64String('" + encoded + "');"
                + "$e=[Text.Encoding]::UTF8.GetBytes('" + SERVICE + "');"
                + "$p=[System.Security.Cryptography.ProtectedData]::Protect($b,$e,'CurrentUser');"
                + "[Convert]::ToBase64String($p)";
        return runPowerShell(script).trim();
    }

    private String dpapiUnprotect(String encoded) throws Exception {
        String script = "$b=[Convert]::FromBase64String('" + encoded + "');"
                + "$e=[Text.Encoding]::UTF8.GetBytes('" + SERVICE + "');"
                + "$p=[System.Security.Cryptography.ProtectedData]::Unprotect($b,$e,'CurrentUser');"
                + "[Text.Encoding]::UTF8.GetString($p)";
        return runPowerShell(script);
    }

    private static String runPowerShell(String script) throws Exception {
        Process p = new ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", script)
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) throw new IOException("DPAPI call failed: " + out);
        return out;
    }
}
