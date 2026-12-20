package com.oviagent.host.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一的 JSON 工具：与 Python {@code util.dumps/loads} 一致，
 * 输出紧凑格式（无空格分隔符），字段名保持 snake_case。
 */
public final class Json {

    public static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false);

    private Json() {}

    public static String dumps(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON serialization failed", e);
        }
    }

    public static JsonNode loads(String text, JsonNode defaultValue) {
        if (text == null || text.isEmpty()) {
            return defaultValue;
        }
        try {
            return MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid JSON: " + e.getOriginalMessage(), e);
        }
    }

    public static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }

    public static ArrayNode arr() {
        return MAPPER.createArrayNode();
    }

    public static ObjectNode obj(Object... kv) {
        ObjectNode node = obj();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            node.set(String.valueOf(kv[i]), MAPPER.valueToTree(kv[i + 1]));
        }
        return node;
    }

    public static Map<String, Object> toMap(Object value) {
        if (value == null) {
            return new LinkedHashMap<>();
        }
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
            return out;
        }
        return MAPPER.convertValue(value, LinkedHashMap.class);
    }

    public static Map<String, Object> toMap(JsonNode node) {
        if (node == null || node.isNull() || !node.isObject()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> out = new LinkedHashMap<>();
        node.fields().forEachRemaining(e -> out.put(e.getKey(), MAPPER.convertValue(e.getValue(), Object.class)));
        return out;
    }

    public static List<Object> toList(JsonNode node) {
        if (node == null || node.isNull() || !node.isArray()) {
            return List.of();
        }
        return MAPPER.convertValue(node, List.class);
    }

    public static Object toJava(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return MAPPER.convertValue(node, Object.class);
    }

    public static String str(Map<String, Object> map, String key, String def) {
        Object v = map == null ? null : map.get(key);
        return v == null ? def : String.valueOf(v);
    }

    public static String str(Map<String, Object> map, String key) {
        return str(map, key, null);
    }

    public static boolean truthy(Object value) {
        if (value == null) return false;
        if (value instanceof Boolean b) return b;
        if (value instanceof Number n) return n.doubleValue() != 0;
        if (value instanceof String s) return !s.isEmpty() && !"false".equalsIgnoreCase(s) && !"0".equals(s);
        if (value instanceof Map<?, ?> m) return !m.isEmpty();
        if (value instanceof Iterable<?> it) return it.iterator().hasNext();
        return true;
    }

    /** 深度合并两个 JSON 对象（right 覆盖 left），对应 Python 常见的字典展开更新。 */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> merge(Map<String, Object> left, Map<String, Object> right) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (left != null) out.putAll(left);
        if (right != null) {
            for (Map.Entry<String, Object> e : right.entrySet()) {
                Object lv = out.get(e.getKey());
                Object rv = e.getValue();
                if (lv instanceof Map<?, ?> && rv instanceof Map<?, ?>) {
                    out.put(e.getKey(), merge((Map<String, Object>) lv, (Map<String, Object>) rv));
                } else {
                    out.put(e.getKey(), rv);
                }
            }
        }
        return out;
    }
}
