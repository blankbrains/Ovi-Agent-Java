package com.oviagent.host.database;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 单行查询结果（列名 → 值），对应 Python 的 aiosqlite.Row。 */
public class Row extends LinkedHashMap<String, Object> {

    public Row() {}

    public Row(Map<String, Object> source) {
        super(source);
    }

    public String str(String column) {
        Object v = get(column);
        return v == null ? null : String.valueOf(v);
    }

    public String str(String column, String def) {
        Object v = get(column);
        return v == null ? def : String.valueOf(v);
    }

    public long longVal(String column, long def) {
        Object v = get(column);
        if (v == null) return def;
        if (v instanceof Number n) return n.longValue();
        try {
            return Long.parseLong(String.valueOf(v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public int intVal(String column, int def) {
        return (int) longVal(column, def);
    }

    public boolean isNull(String column) {
        return get(column) == null;
    }

    public boolean has(String column) {
        return containsKey(column);
    }

    public Set<String> columns() {
        return keySet();
    }
}
