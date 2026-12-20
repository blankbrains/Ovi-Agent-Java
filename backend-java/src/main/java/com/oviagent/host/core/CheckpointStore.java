package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 与 Python {@code ovi_agent.checkpoint} 对齐：保存模型请求边界状态供恢复。 */
public class CheckpointStore {

    private final Database db;

    public CheckpointStore(Database db) {
        this.db = db;
    }

    public Map<String, Object> save(String runId, String conversationId, int sequence, Map<String, Object> state) {
        String stamp = Util.now();
        try {
            db.execute("INSERT INTO checkpoints(run_id,conversation_id,sequence,data_json,created_at,updated_at) "
                            + "VALUES(?,?,?,?,?,?) ON CONFLICT(run_id) DO UPDATE SET "
                            + "sequence=excluded.sequence,data_json=excluded.data_json,updated_at=excluded.updated_at",
                    runId, conversationId, sequence, Json.dumps(state), stamp, stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("run_id", runId);
        out.put("conversation_id", conversationId);
        out.put("sequence", sequence);
        out.put("state", state);
        out.put("updated_at", stamp);
        return out;
    }

    public Map<String, Object> get(String runId) {
        try {
            Row row = db.fetchOne("SELECT * FROM checkpoints WHERE run_id=?", runId);
            if (row == null) return null;
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("run_id", row.str("run_id"));
            out.put("conversation_id", row.str("conversation_id"));
            out.put("sequence", row.intVal("sequence", 0));
            out.put("state", Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
            out.put("created_at", row.str("created_at"));
            out.put("updated_at", row.str("updated_at"));
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> cloneForRecovery(String sourceRunId, String targetRunId) {
        Map<String, Object> checkpoint = get(sourceRunId);
        if (checkpoint == null) return null;
        Map<String, Object> state = new LinkedHashMap<>(castMap(checkpoint.get("state")));
        state.put("recovered_from_run_id", sourceRunId);
        return save(targetRunId, (String) checkpoint.get("conversation_id"),
                (Integer) checkpoint.get("sequence"), state);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castMap(Object value) {
        return value instanceof Map<?, ?> m ? (Map<String, Object>) m : new LinkedHashMap<>();
    }
}
