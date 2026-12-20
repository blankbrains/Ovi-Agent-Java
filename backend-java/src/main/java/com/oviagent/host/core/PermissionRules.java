package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 与 Python {@code ovi_agent.permissions} 对齐：按完整工具参数匹配持久授权规则。 */
public class PermissionRules {

    public static final int MATCHER_VERSION = 2;

    public static class PermissionVerdict {
        public final String effect;
        public final String ruleId;

        public PermissionVerdict(String effect, String ruleId) {
            this.effect = effect;
            this.ruleId = ruleId;
        }

        public boolean decided() {
            return "allow".equals(effect) || "deny".equals(effect);
        }
    }

    private final Database db;
    private byte[] signingKey;

    public PermissionRules(Database db, byte[] signingKey) {
        this.db = db;
        this.signingKey = signingKey;
    }

    public void setSigningKey(byte[] key) {
        if (key == null || key.length < 32) {
            throw new IllegalArgumentException("permission signing key must be at least 32 bytes");
        }
        this.signingKey = key;
    }

    public byte[] signingKey() {
        return signingKey;
    }

    public Map<String, Object> matcherFor(Map<String, Object> arguments) {
        if (signingKey == null) {
            throw new IllegalStateException("persistent permission signing key is unavailable");
        }
        // JSON 规范化后，字段顺序不同也能匹配；HMAC 避免持久化明文参数或易猜测的普通哈希。
        String canonical = Json.dumps(sortKeys(arguments == null ? Map.of() : arguments));
        String digest = hmacSha256Hex(canonical);
        Map<String, Object> matcher = new LinkedHashMap<>();
        matcher.put("version", MATCHER_VERSION);
        matcher.put("arguments_hmac", digest);
        return matcher;
    }

    private boolean matches(Map<String, Object> matcher, Map<String, Object> arguments) {
        if (matcher == null) return false;
        Object version = matcher.get("version");
        if (!(version instanceof Number n) || n.intValue() != MATCHER_VERSION) return false;
        if (!(matcher.get("arguments_hmac") instanceof String expected)) return false;
        if (signingKey == null) return false;
        String actual = String.valueOf(matcherFor(arguments).get("arguments_hmac"));
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    public PermissionVerdict evaluate(String toolName, String conversationId, String runId, Map<String, Object> arguments) {
        List<Row> rows;
        try {
            rows = db.fetchAll("SELECT * FROM permission_rules WHERE tool_name=? ORDER BY created_at DESC", toolName);
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        List<Row> candidates = new ArrayList<>();
        List<Integer> priorities = new ArrayList<>();
        for (Row row : rows) {
            String scope = row.str("scope", "");
            String scopeId = row.str("scope_id", "");
            if ("run".equals(scope) && !scopeId.equals(runId)) continue;
            if ("conversation".equals(scope) && !scopeId.equals(conversationId == null ? "" : conversationId)) continue;
            if (!Set.of("global", "conversation", "run").contains(scope)) continue;
            Map<String, Object> matcher = Json.toMap(Json.loads(row.str("matcher_json", "{}"), null));
            if (!matches(matcher, arguments)) continue;
            int priority = "global".equals(scope) ? 1 : "conversation".equals(scope) ? 2 : 3;
            candidates.add(row);
            priorities.add(priority);
        }
        if (candidates.isEmpty()) {
            return new PermissionVerdict("ask", null);
        }
        // 优先采用范围更窄的规则；同一范围内采用最新规则。
        int best = 0;
        for (int i = 1; i < candidates.size(); i++) {
            int cmp = Integer.compare(priorities.get(i), priorities.get(best));
            if (cmp > 0 || (cmp == 0 && String.valueOf(candidates.get(i).str("created_at", ""))
                    .compareTo(String.valueOf(candidates.get(best).str("created_at", ""))) >= 0)) {
                best = i;
            }
        }
        Row selected = candidates.get(best);
        return new PermissionVerdict(selected.str("effect", "ask"), selected.str("id"));
    }

    public Map<String, Object> add(String toolName, String effect, String scope, String scopeId,
                                   Map<String, Object> arguments, String description) {
        if (!Set.of("allow", "deny").contains(effect)) {
            throw new IllegalArgumentException("permission effect must be allow or deny");
        }
        if (!Set.of("run", "conversation", "global").contains(scope)) {
            throw new IllegalArgumentException("permission scope must be run, conversation, or global");
        }
        Map<String, Object> matcher = matcherFor(arguments);
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("id", Util.uid());
        rule.put("tool_name", toolName);
        rule.put("effect", effect);
        rule.put("scope", scope);
        rule.put("scope_id", "global".equals(scope) ? "*" : scopeId);
        rule.put("matcher", matcher);
        rule.put("description", description);
        rule.put("created_at", Util.now());
        try {
            db.execute("INSERT INTO permission_rules(id,tool_name,effect,scope,scope_id,matcher_json,description,created_at) "
                            + "VALUES(?,?,?,?,?,?,?,?)",
                    rule.get("id"), toolName, effect, scope, rule.get("scope_id"),
                    Json.dumps(matcher), description, rule.get("created_at"));
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return rule;
    }

    private static Map<String, Object> sortKeys(Map<String, Object> map) {
        Map<String, Object> sorted = new TreeMap<>();
        for (Map.Entry<String, Object> e : map.entrySet()) {
            sorted.put(e.getKey(), sortValue(e.getValue()));
        }
        return sorted;
    }

    private static Object sortValue(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) sorted.put(String.valueOf(e.getKey()), sortValue(e.getValue()));
            return sorted;
        }
        if (value instanceof List<?> l) {
            List<Object> out = new ArrayList<>();
            for (Object v : l) out.add(sortValue(v));
            return out;
        }
        return value;
    }

    private String hmacSha256Hex(String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(signingKey, "HmacSHA256"));
            byte[] digest = mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC failed", e);
        }
    }
}
