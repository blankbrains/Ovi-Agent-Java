package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 与 Python {@code ovi_agent.evidence} 对齐：保存工具结果证据并用哈希核对原始输出。 */
public class EvidenceStore {

    private final Database db;
    private final int maxRecords;

    public EvidenceStore(Database db) {
        this(db, 10_000);
    }

    public EvidenceStore(Database db, int maxRecords) {
        this.db = db;
        this.maxRecords = maxRecords;
    }

    public Map<String, Object> record(String runId, String kind, Map<String, Object> data) {
        try {
            Row run = db.fetchOne("SELECT conversation_id FROM runs WHERE id=?", runId);
            String raw = String.valueOf(data.get("output") == null ? "" : data.get("output"));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", Util.uid());
            item.put("run_id", runId);
            item.put("conversation_id", run == null ? null : run.str("conversation_id"));
            item.put("kind", kind);
            item.put("tool_call_id", data.get("tool_call_id"));
            item.put("task_id", data.get("task_id"));
            item.put("task_step", data.get("task_step"));
            item.put("content_sha256", RuntimePolicy.sha256Hex(raw.getBytes(StandardCharsets.UTF_8)));
            item.put("data", data);
            item.put("created_at", Util.now());
            db.execute("INSERT INTO evidence(id,run_id,kind,data_json,created_at) VALUES(?,?,?,?,?)",
                    item.get("id"), runId, kind, Json.dumps(item), item.get("created_at"));
            db.execute("DELETE FROM evidence WHERE id IN (SELECT id FROM evidence ORDER BY created_at DESC LIMIT -1 OFFSET ?)",
                    maxRecords);
            return item;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> get(String evidenceId) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM evidence WHERE id=?", evidenceId);
            if (row == null) throw new KeyNotFoundException("evidence not found");
            return withLegacyMarker(Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> search(String query, String runId, String kind, int limit) {
        List<String> clauses = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (runId != null && !runId.isEmpty()) {
            clauses.add("run_id=?");
            values.add(runId);
        }
        if (kind != null && !kind.isEmpty()) {
            clauses.add("kind=?");
            values.add(kind);
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        List<Map<String, Object>> items = new ArrayList<>();
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM evidence" + where + " ORDER BY created_at DESC", values.toArray());
            for (Row row : rows) {
                items.add(withLegacyMarker(Json.toMap(Json.loads(row.str("data_json", "{}"), null))));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Set<String> terms = new LinkedHashSet<>();
        if (query != null) {
            for (String part : query.split("\\s+")) {
                if (!part.isEmpty()) terms.add(part.toLowerCase(Locale.ROOT));
            }
        }
        if (!terms.isEmpty()) {
            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> item : items) {
                String dumped = Json.dumps(item).toLowerCase(Locale.ROOT);
                Set<String> words = new LinkedHashSet<>(List.of(dumped.split("\\s+")));
                boolean any = false;
                for (String t : terms) if (words.contains(t)) { any = true; break; }
                boolean all = true;
                for (String t : terms) if (!dumped.contains(t)) { all = false; break; }
                if (any || all) filtered.add(item);
            }
            items = filtered;
        }
        int cap = Math.max(1, Math.min(limit, 100));
        return items.size() > cap ? new ArrayList<>(items.subList(0, cap)) : items;
    }

    private static Map<String, Object> withLegacyMarker(Map<String, Object> item) {
        if (!item.containsKey("conversation_id") || !item.containsKey("content_sha256")) {
            Map<String, Object> copy = new LinkedHashMap<>(item);
            copy.put("legacy_format", true);
            return copy;
        }
        return item;
    }

    public static class KeyNotFoundException extends RuntimeException {
        public KeyNotFoundException(String message) {
            super(message);
        }
    }
}
