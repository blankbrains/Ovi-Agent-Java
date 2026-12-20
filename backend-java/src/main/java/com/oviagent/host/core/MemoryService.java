package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 与 Python {@code ovi_agent.memory} 对齐：长期记忆候选、人工审核、版本修订与归档。 */
public class MemoryService {

    public interface ReflectionModel {
        String reflect(String prompt);
    }

    public static final List<String> REQUIRED_CHECKS =
            List.of("relevance", "source", "applicability", "sensitive_information", "prompt_injection");

    private final Database db;
    private final int maxActive;
    public final MemoryMarkdownStore store;
    public final MemorySearch search;

    public MemoryService(Database db, int maxActive, MemorySearch.EmbeddingAdapter embedding) {
        this.db = db;
        this.maxActive = maxActive;
        this.store = new MemoryMarkdownStore(db);
        this.search = new MemorySearch(db, embedding);
    }

    public MemoryService(Database db) {
        this(db, 50, null);
    }

    public MemoryService(Database db, MemorySearch.EmbeddingAdapter embedding) {
        this(db, 50, embedding);
    }

    public void initialize() {
        store.reconcile();
        search.rebuild();
    }

    /** 保留旧数据，但将未经审核的记忆降为候选，避免直接进入模型上下文。 */
    public void migrateUnreviewed() {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active'");
            for (Row row : rows) {
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                Object review = item.get("review");
                if (!(review instanceof Map<?, ?> rm && !rm.isEmpty())) {
                    item.put("status", "candidate");
                    item.put("source_ref", item.get("source_ref") == null || String.valueOf(item.get("source_ref")).isEmpty()
                            ? "legacy_memory" : item.get("source_ref"));
                    item.put("updated_at", Util.now());
                    Map<String, Boolean> flags = KnowledgeScan.scan(
                            str(item.get("title")) + "\n" + str(item.get("summary")) + "\n" + str(item.get("content")));
                    item.put("risk_flags", flags);
                    save(item);
                }
            }
            Object raw = db.getJson("core_memory_entries", new LinkedHashMap<>());
            if (raw instanceof Map<?, ?> rawMap) {
                Map<String, Object> retained = new LinkedHashMap<>();
                boolean changed = false;
                for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                    String key = String.valueOf(e.getKey());
                    Object value = e.getValue();
                    boolean reviewed = value instanceof Map<?, ?> vm && Boolean.TRUE.equals(vm.get("reviewed"));
                    if (reviewed) {
                        retained.put(key, value);
                        continue;
                    }
                    changed = true;
                    String content = value instanceof Map<?, ?> vm ? str(vm.get("value")) : String.valueOf(value);
                    if (!content.isBlank()) {
                        Map<String, Object> params = new LinkedHashMap<>();
                        params.put("title", "Core memory: " + key);
                        params.put("summary", "Imported core fact pending review");
                        params.put("content", content);
                        params.put("reason", "legacy_core_memory");
                        params.put("source_ref", "legacy_core_memory");
                        params.put("core_key", key);
                        create(params);
                    }
                }
                if (changed) {
                    db.setJson("core_memory_entries", retained);
                    store.writeCore(retained);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> list() {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories ORDER BY updated_at DESC");
            List<Map<String, Object>> items = new ArrayList<>();
            for (Row row : rows) items.add(Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
            List<Map<String, Object>> active = filterStatus(items, "active");
            List<Map<String, Object>> archived = filterStatus(items, "archived");
            List<Map<String, Object>> candidates = filterStatus(items, "candidate");
            List<Map<String, Object>> quarantined = filterStatus(items, "quarantined");
            List<Map<String, Object>> superseded = filterStatus(items, "superseded");
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("core", renderCore());
            out.put("core_entries", coreEntriesDetailed());
            out.put("active", active);
            out.put("archived", archived);
            out.put("candidates", candidates);
            out.put("quarantined", quarantined);
            out.put("superseded", superseded);
            out.put("active_count", active.size());
            out.put("max_active", maxActive);
            Map<String, Object> maintenance = new LinkedHashMap<>();
            maintenance.put("last_run_at", null);
            maintenance.put("archived", 0);
            Object saved = db.getJson("memory_maintenance_state", maintenance);
            out.put("maintenance", saved instanceof Map<?, ?> ? saved : maintenance);
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Map<String, Object>> filterStatus(List<Map<String, Object>> items, String status) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> item : items) if (status.equals(item.get("status"))) out.add(item);
        return out;
    }

    /** 新记忆先作为候选保存；是否成为可注入上下文的事实由审核流程决定。 */
    public Map<String, Object> create(Map<String, Object> params) {
        String title = str(params.get("title"));
        String summary = str(params.get("summary"));
        String content = str(params.get("content"));
        String reason = params.get("reason") == null ? "agent_tool" : String.valueOf(params.get("reason"));
        String sourceRef = params.get("source_ref") == null ? null : String.valueOf(params.get("source_ref"));
        String applicability = params.get("applicability") == null ? "user" : String.valueOf(params.get("applicability"));
        String supersedesId = params.get("supersedes_id") == null ? null : String.valueOf(params.get("supersedes_id"));
        String coreKey = params.get("core_key") == null ? null : String.valueOf(params.get("core_key"));
        String sourceType = params.get("source_type") == null ? "manual" : String.valueOf(params.get("source_type"));
        String stamp = Util.now();
        Map<String, Object> previous = supersedesId != null ? get(supersedesId, false) : null;
        if (previous != null && !Set.of("active", "quarantined").contains(String.valueOf(previous.get("status")))) {
            throw new IllegalArgumentException("Only active or quarantined memories can be revised");
        }
        Map<String, Object> memory = new LinkedHashMap<>();
        memory.put("id", Util.uid());
        memory.put("title", clip(title.strip(), 120).isEmpty() ? "Memory" : clip(title.strip(), 120));
        memory.put("summary", summary.strip());
        memory.put("content", content.strip());
        memory.put("created_at", stamp);
        memory.put("updated_at", stamp);
        memory.put("last_accessed_at", stamp);
        memory.put("access_count", 0);
        memory.put("revision", previous == null ? 1 : RuntimePolicy.intVal(previous.get("revision")) + 1);
        memory.put("lineage_id", previous == null ? null : (previous.get("lineage_id") != null ? previous.get("lineage_id") : previous.get("id")));
        memory.put("supersedes_id", supersedesId);
        memory.put("source_ref", (sourceRef == null ? reason : sourceRef).strip());
        memory.put("source_type", sourceType);
        memory.put("applicability", applicability.strip());
        memory.put("core_key", coreKey);
        memory.put("risk_flags", KnowledgeScan.scan(title + "\n" + summary + "\n" + content));
        memory.put("status", "candidate");
        memory.put("last_update_reason", reason);
        memory.put("archive_reason", null);
        if (memory.get("lineage_id") == null) memory.put("lineage_id", memory.get("id"));
        try {
            db.execute("INSERT INTO memories(id,data_json,status,updated_at) VALUES(?,?,?,?)",
                    memory.get("id"), Json.dumps(memory), "candidate", stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        store.write(memory);
        return memory;
    }

    public Map<String, Object> get(String memoryId, boolean touch) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM memories WHERE id=?", memoryId);
            if (row == null) throw new KeyNotFoundException("memory not found");
            Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
            if (touch) {
                memory.put("access_count", RuntimePolicy.intVal(memory.get("access_count")) + 1);
                memory.put("last_accessed_at", Util.now());
                save(memory);
            }
            return memory;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> update(String memoryId, Map<String, Object> changes) {
        Map<String, Object> memory = get(memoryId, false);
        String status = String.valueOf(memory.get("status"));
        String reason = changes.get("reason") == null ? "agent_tool" : String.valueOf(changes.get("reason"));
        if (Set.of("active", "quarantined").contains(status)) {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("title", changes.get("title") != null ? changes.get("title") : memory.get("title"));
            params.put("summary", changes.get("summary") != null ? changes.get("summary") : memory.get("summary"));
            params.put("content", changes.get("content") != null ? changes.get("content") : memory.get("content"));
            params.put("reason", reason);
            params.put("source_ref", changes.get("source_ref") != null ? changes.get("source_ref") : reason);
            params.put("applicability", memory.get("applicability") == null ? "user" : memory.get("applicability"));
            params.put("supersedes_id", memoryId);
            params.put("core_key", memory.get("core_key"));
            params.put("source_type", changes.get("source_type") != null ? changes.get("source_type")
                    : (memory.get("source_type") == null ? "manual" : memory.get("source_type")));
            return create(params);
        }
        if (!"candidate".equals(status)) {
            throw new IllegalArgumentException("Only a candidate or active memory can be updated");
        }
        if (changes.get("title") != null) memory.put("title", clip(String.valueOf(changes.get("title")).strip(), 120));
        if (changes.get("summary") != null) memory.put("summary", String.valueOf(changes.get("summary")).strip());
        if (changes.get("content") != null) memory.put("content", String.valueOf(changes.get("content")).strip());
        memory.put("revision", RuntimePolicy.intVal(memory.get("revision")) + 1);
        memory.put("updated_at", Util.now());
        memory.put("last_update_reason", reason);
        if (changes.get("source_ref") != null && !String.valueOf(changes.get("source_ref")).isEmpty()) {
            memory.put("source_ref", changes.get("source_ref"));
        }
        if (changes.get("source_type") != null && !String.valueOf(changes.get("source_type")).isEmpty()) {
            memory.put("source_type", changes.get("source_type"));
        }
        memory.put("risk_flags", KnowledgeScan.scan(str(memory.get("title")) + "\n" + str(memory.get("summary")) + "\n" + str(memory.get("content"))));
        save(memory);
        return memory;
    }

    public Map<String, Object> approve(String memoryId, String reviewer, Map<String, Boolean> checks) {
        validateReview(reviewer, checks);
        Map<String, Object> memory;
        Map<String, Object> previous = null;
        String previousId;
        try {
            Object[] holder = new Object[2];
            db.immediateTransaction(c -> {
                Row row = Database.queryOne(c, "SELECT data_json FROM memories WHERE id=?", memoryId);
                if (row == null) throw new KeyNotFoundException("memory not found");
                Map<String, Object> current = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (!"candidate".equals(current.get("status"))) {
                    throw new IllegalArgumentException("Only a candidate can be approved");
                }
                current.put("risk_flags", KnowledgeScan.scan(
                        str(current.get("title")) + "\n" + str(current.get("summary")) + "\n" + str(current.get("content"))));
                if (KnowledgeScan.anyFlag(castFlags(current.get("risk_flags")))) {
                    throw new IllegalArgumentException("Candidate contains a secret or instruction pattern; revise it before approval");
                }
                if ("run".equals(current.get("source_type"))
                        && Database.queryOne(c, "SELECT 1 FROM runs WHERE id=?", current.get("source_ref")) == null) {
                    throw new IllegalArgumentException("Candidate source run cannot be verified");
                }
                String prevId = current.get("supersedes_id") == null ? null : String.valueOf(current.get("supersedes_id"));
                String stamp = Util.now();
                if (prevId != null) {
                    Row priorRow = Database.queryOne(c, "SELECT data_json FROM memories WHERE id=?", prevId);
                    Map<String, Object> prior = priorRow == null ? null : Json.toMap(Json.loads(priorRow.str("data_json", "{}"), null));
                    if (prior == null || !Set.of("active", "quarantined").contains(String.valueOf(prior.get("status")))) {
                        throw new IllegalArgumentException("The replaced memory is no longer current");
                    }
                    prior.put("status", "superseded");
                    prior.put("replaced_by_id", memoryId);
                    prior.put("updated_at", stamp);
                    Database.update(c, "UPDATE memories SET data_json=?,status=?,updated_at=? WHERE id=?",
                            Json.dumps(prior), "superseded", stamp, prevId);
                    holder[1] = prior;
                }
                Map<String, Object> review = new LinkedHashMap<>();
                review.put("reviewer", reviewer.strip());
                review.put("checks", checks);
                review.put("reviewed_at", stamp);
                current.put("status", "active");
                current.put("review", review);
                current.put("updated_at", stamp);
                Database.update(c, "UPDATE memories SET data_json=?,status=?,updated_at=? WHERE id=?",
                        Json.dumps(current), "active", stamp, memoryId);
                holder[0] = current;
                return null;
            });
            @SuppressWarnings("unchecked")
            Map<String, Object> approved = (Map<String, Object>) holder[0];
            @SuppressWarnings("unchecked")
            Map<String, Object> prior = (Map<String, Object>) holder[1];
            memory = approved;
            previous = prior;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        if (previous != null) {
            store.write(previous);
            search.sync(previous);
        }
        store.write(memory);
        search.sync(memory);
        if (memory.get("core_key") != null && !String.valueOf(memory.get("core_key")).isEmpty()) {
            updateCore(String.valueOf(memory.get("core_key")), str(memory.get("content")));
        }
        maintain(null);
        return memory;
    }

    public Map<String, Object> quarantine(String memoryId, String reason) {
        if (reason == null || reason.strip().isEmpty()) throw new IllegalArgumentException("A quarantine reason is required");
        Map<String, Object> memory = get(memoryId, false);
        if (!Set.of("candidate", "active").contains(String.valueOf(memory.get("status")))) {
            throw new IllegalArgumentException("Only a candidate or active memory can be quarantined");
        }
        memory.put("status", "quarantined");
        memory.put("quarantine_reason", reason.strip());
        memory.put("updated_at", Util.now());
        save(memory);
        if (memory.get("core_key") != null && !String.valueOf(memory.get("core_key")).isEmpty()) {
            removeCore(String.valueOf(memory.get("core_key")));
        }
        return memory;
    }

    public List<Map<String, Object>> history(String memoryId) {
        Map<String, Object> item = get(memoryId, false);
        String lineage = item.get("lineage_id") != null ? String.valueOf(item.get("lineage_id")) : String.valueOf(item.get("id"));
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories ORDER BY updated_at DESC");
            List<Map<String, Object>> out = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                String ml = memory.get("lineage_id") != null ? String.valueOf(memory.get("lineage_id")) : String.valueOf(memory.get("id"));
                if (lineage.equals(ml)) out.add(memory);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> archive(String memoryId, String reason) {
        Map<String, Object> memory = get(memoryId, false);
        if (!"active".equals(memory.get("status"))) {
            throw new IllegalArgumentException("Only an active memory can be archived");
        }
        memory.put("status", "archived");
        memory.put("archive_reason", reason);
        memory.put("updated_at", Util.now());
        memory.put("revision", RuntimePolicy.intVal(memory.get("revision")) + 1);
        save(memory);
        if (memory.get("core_key") != null && !String.valueOf(memory.get("core_key")).isEmpty()) {
            removeCore(String.valueOf(memory.get("core_key")));
        }
        return memory;
    }

    public String index() {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active' ORDER BY updated_at DESC");
            List<String> lines = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                lines.add("- " + memory.get("id") + ": " + str(memory.get("title")) + " — " + str(memory.get("summary")));
            }
            return String.join("\n", lines);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One Run receives at most five relevant reviewed cues, never full bodies. */
    public String recall(String query) {
        List<Map<String, Object>> memories;
        try {
            memories = search.recall(query, 5);
        } catch (Exception e) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> memory : memories) {
            String title = clip(str(memory.get("title")).replace("\n", " "), 120);
            String summary = clip(str(memory.get("summary")).replace("\n", " "), 300);
            lines.add("- " + memory.get("id") + ": " + title + " — " + summary);
        }
        return clip(String.join("\n", lines), 2400);
    }

    public Map<String, Object> coreEntries() {
        Map<String, Object> data = toMap(db.getJson("core_memory_entries", new LinkedHashMap<>()));
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : data.entrySet()) {
            Object value = e.getValue();
            out.put(e.getKey(), value instanceof Map<?, ?> m ? str(m.get("value")) : String.valueOf(value));
        }
        return out;
    }

    public List<Map<String, Object>> coreEntriesDetailed() {
        Map<String, Object> data = toMap(db.getJson("core_memory_entries", new LinkedHashMap<>()));
        List<Map<String, Object>> result = new ArrayList<>();
        for (String key : new TreeMap<>(data).keySet()) {
            Object raw = data.get(key);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", key);
            if (raw instanceof Map<?, ?> m) {
                for (Map.Entry<?, ?> e : m.entrySet()) row.put(String.valueOf(e.getKey()), e.getValue());
            } else {
                row.put("value", String.valueOf(raw));
                row.put("revision", 1);
                row.put("updated_at", null);
            }
            result.add(row);
        }
        return result;
    }

    public String renderCore() {
        Map<String, Object> entries = coreEntries();
        List<String> lines = new ArrayList<>();
        for (String key : new TreeMap<>(entries).keySet()) {
            lines.add("- " + key + ": " + entries.get(key));
        }
        return String.join("\n", lines);
    }

    public Map<String, Object> updateCore(String key, String value) {
        String normalized = key.strip().toLowerCase().replace(" ", "_");
        if (normalized.length() > 80) normalized = normalized.substring(0, 80);
        if (normalized.isEmpty()) throw new IllegalArgumentException("core memory key is required");
        Map<String, Object> entries = toMap(db.getJson("core_memory_entries", new LinkedHashMap<>()));
        Object previous = entries.get(normalized);
        int revision = previous instanceof Map<?, ?> pm ? RuntimePolicy.intVal(pm.get("revision")) + 1 : 1;
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("value", value.strip());
        entry.put("revision", revision);
        entry.put("updated_at", Util.now());
        entry.put("reviewed", true);
        entries.put(normalized, entry);
        db.setJson("core_memory_entries", entries);
        store.writeCore(entries);
        return coreEntries();
    }

    public Map<String, Object> removeCore(String key) {
        Map<String, Object> entries = toMap(db.getJson("core_memory_entries", new LinkedHashMap<>()));
        entries.remove(key.strip().toLowerCase().replace(" ", "_"));
        db.setJson("core_memory_entries", entries);
        store.writeCore(entries);
        return coreEntries();
    }

    public List<Map<String, Object>> maintain(ReflectionModel model) {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active'");
            List<Map<String, Object>> memories = new ArrayList<>();
            for (Row row : rows) memories.add(Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
            if (memories.size() <= maxActive) return List.of();
            memories.sort((a, b) -> {
                int cmp = Double.compare(retentionScore(b), retentionScore(a));
                return cmp != 0 ? cmp : str(a.get("updated_at")).compareTo(str(b.get("updated_at")));
            });
            int take = Math.min(memories.size(), Math.max(20, memories.size() - maxActive + 10));
            List<Map<String, Object>> candidates = new ArrayList<>(memories.subList(0, take));
            if (model == null) {
                Map<String, Object> state = new LinkedHashMap<>();
                state.put("last_run_at", Util.now());
                state.put("archived", 0);
                state.put("deferred", memories.size() - maxActive);
                state.put("reason", "maintenance_model_unavailable");
                db.setJson("memory_maintenance_state", state);
                return List.of();
            }
            List<Map<String, Object>> listed = new ArrayList<>();
            for (Map<String, Object> item : candidates) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", item.get("id"));
                row.put("title", item.get("title"));
                row.put("summary", item.get("summary"));
                row.put("access_count", item.get("access_count"));
                row.put("updated_at", item.get("updated_at"));
                listed.add(row);
            }
            String prompt = "Memory capacity is full. Decide which of the listed candidate memories to archive or defer. "
                    + "Never invent IDs. Prefer defer when uncertain. Return strict JSON: "
                    + "{\"decisions\":[{\"id\":\"candidate-id\",\"action\":\"archive|defer\",\"reason\":\"...\"}]}. "
                    + "Archive at most " + (memories.size() - maxActive) + " memories. Archived memories remain recoverable.\n\n"
                    + Json.dumps(listed);
            List<Object> decisions;
            try {
                Map<String, Object> payload = jsonObject(model.reflect(prompt));
                decisions = payload.get("decisions") instanceof List<?> l ? new ArrayList<>(l) : List.of();
            } catch (Exception e) {
                Map<String, Object> state = new LinkedHashMap<>();
                state.put("last_run_at", Util.now());
                state.put("archived", 0);
                state.put("deferred", memories.size() - maxActive);
                state.put("reason", "model_failed: " + e.getClass().getSimpleName());
                db.setJson("memory_maintenance_state", state);
                return List.of();
            }
            Set<String> candidateIds = new LinkedHashSet<>();
            for (Map<String, Object> item : candidates) candidateIds.add(String.valueOf(item.get("id")));
            List<Map<String, Object>> archived = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (Object d : decisions) {
                if (!(d instanceof Map<?, ?> dm)) continue;
                String memoryId = dm.get("id") == null ? "" : String.valueOf(dm.get("id"));
                if (seen.contains(memoryId) || !candidateIds.contains(memoryId)) continue;
                seen.add(memoryId);
                if ("archive".equals(dm.get("action")) && archived.size() < memories.size() - maxActive) {
                    String reason = dm.get("reason") == null ? "" : String.valueOf(dm.get("reason"));
                    archived.add(archive(memoryId, "capacity_maintenance: " + clip(reason, 200)));
                }
            }
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("last_run_at", Util.now());
            state.put("archived", archived.size());
            state.put("deferred", Math.max(0, memories.size() - archived.size() - maxActive));
            db.setJson("memory_maintenance_state", state);
            return archived;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean shouldReflect(String userText, String assistantText) {
        String joined = (userText + "\n" + assistantText).strip();
        if (joined.length() < 12) return false;
        String[] markers = {"prefer", "always", "remember", "my name", "i am", "decided", "constraint",
                "偏好", "以后", "记住", "我的", "决定", "约束", "长期"};
        if (joined.length() >= 240) return true;
        String lower = joined.toLowerCase();
        for (String marker : markers) if (lower.contains(marker)) return true;
        return false;
    }

    public List<Map<String, Object>> reflect(String userText, String assistantText, ReflectionModel model, String runId) {
        String prompt = "Extract only stable user preferences, durable facts, important decisions, or reusable knowledge from this run. "
                + "Do not store transient task details. Return strict JSON: "
                + "{\"memories\":[{\"title\":\"...\",\"summary\":\"...\",\"content\":\"...\"}],\"core_updates\":{\"key\":\"value\"}}.\n\n"
                + "USER:\n" + tail(userText, 12000) + "\n\nASSISTANT:\n" + tail(assistantText, 12000);
        String raw = model.reflect(prompt);
        Map<String, Object> payload = jsonObject(raw);
        List<Map<String, Object>> created = new ArrayList<>();
        List<?> memoryItems = payload.get("memories") instanceof List<?> l ? l : List.of();
        for (int i = 0; i < Math.min(memoryItems.size(), 5); i++) {
            Object rawItem = memoryItems.get(i);
            if (!(rawItem instanceof Map<?, ?> im) || im.get("content") == null || String.valueOf(im.get("content")).isEmpty()) continue;
            double confidence = im.get("confidence") == null ? 1.0 : Double.parseDouble(String.valueOf(im.get("confidence")));
            if (confidence < 0.6) continue;
            String title = im.get("title") == null ? "" : String.valueOf(im.get("title"));
            String summary = im.get("summary") == null ? "" : String.valueOf(im.get("summary"));
            Map<String, Object> duplicate = findDuplicate(title, summary);
            String sourceRef = runId == null ? "post_run_reflection" : runId;
            if (duplicate != null) {
                Map<String, Object> changes = new LinkedHashMap<>();
                changes.put("summary", im.get("summary") != null ? summary : str(duplicate.get("summary")));
                changes.put("content", String.valueOf(im.get("content")));
                changes.put("reason", "post_run_reflection");
                changes.put("source_ref", sourceRef);
                changes.put("source_type", runId == null ? "manual" : "run");
                created.add(update(String.valueOf(duplicate.get("id")), changes));
            } else {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("title", im.get("title") == null ? "Memory" : title);
                params.put("summary", summary);
                params.put("content", String.valueOf(im.get("content")));
                params.put("reason", "post_run_reflection");
                params.put("source_ref", sourceRef);
                params.put("source_type", runId == null ? "manual" : "run");
                created.add(create(params));
            }
        }
        if (payload.get("core_updates") instanceof Map<?, ?> updates) {
            int count = 0;
            for (Map.Entry<?, ?> e : updates.entrySet()) {
                if (count++ >= 10) break;
                String key = String.valueOf(e.getKey());
                String value = String.valueOf(e.getValue());
                Map<String, Object> existing = findCoreCandidate(key);
                String sourceRef = runId == null ? "post_run_reflection" : runId;
                if (existing != null) {
                    Map<String, Object> changes = new LinkedHashMap<>();
                    changes.put("content", value);
                    changes.put("reason", "post_run_reflection");
                    changes.put("source_ref", sourceRef);
                    created.add(update(String.valueOf(existing.get("id")), changes));
                } else {
                    Map<String, Object> current = coreEntries();
                    if (value.equals(current.get(key.strip().toLowerCase().replace(" ", "_")))) continue;
                    Map<String, Object> previous = findCoreActive(key);
                    Map<String, Object> params = new LinkedHashMap<>();
                    params.put("title", "Core memory: " + key);
                    params.put("summary", "Stable preference or fact: " + key);
                    params.put("content", value);
                    params.put("reason", "post_run_reflection");
                    params.put("source_ref", sourceRef);
                    params.put("source_type", runId == null ? "manual" : "run");
                    params.put("core_key", key);
                    params.put("supersedes_id", previous == null ? null : previous.get("id"));
                    created.add(create(params));
                }
            }
        }
        return created;
    }

    private Map<String, Object> findCoreCandidate(String key) {
        return findCore(key, "candidate");
    }

    private Map<String, Object> findCoreActive(String key) {
        return findCore(key, "active");
    }

    private Map<String, Object> findCore(String key, String status) {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status=?", status);
            for (Row row : rows) {
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (key.equals(item.get("core_key"))) return item;
            }
            return null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> findDuplicate(String title, String summary) {
        Set<String> target = terms(title + " " + summary);
        if (target.isEmpty()) return null;
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status IN ('active','candidate') "
                    + "ORDER BY CASE status WHEN 'candidate' THEN 0 ELSE 1 END, updated_at DESC");
            for (Row row : rows) {
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                Set<String> existing = terms(str(item.get("title")) + " " + str(item.get("summary")));
                if (existing.isEmpty()) continue;
                Set<String> inter = new LinkedHashSet<>(target);
                inter.retainAll(existing);
                Set<String> union = new LinkedHashSet<>(target);
                union.addAll(existing);
                double jaccard = (double) inter.size() / Math.max(1, union.size());
                if (jaccard >= 0.72) return item;
            }
            return null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private void save(Map<String, Object> memory) {
        try {
            db.execute("UPDATE memories SET data_json=?,status=?,updated_at=? WHERE id=?",
                    Json.dumps(memory), memory.get("status"), memory.get("updated_at"), memory.get("id"));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        store.write(memory);
        search.sync(memory);
    }

    private static double retentionScore(Map<String, Object> memory) {
        int access = RuntimePolicy.intVal(memory.get("access_count"));
        double ageDays;
        try {
            Instant updated = Instant.parse(String.valueOf(memory.get("updated_at")));
            ageDays = Math.max(0.0, Duration.between(updated, Instant.now()).toSeconds() / 86400.0);
        } catch (Exception e) {
            ageDays = 365.0;
        }
        return Math.log1p(access) * 2.0 + Math.max(0.0, 4.0 - ageDays / 30.0)
                + Math.min(2.0, RuntimePolicy.intVal(memory.get("revision")) / 3.0);
    }

    private static Set<String> terms(String text) {
        Set<String> out = new LinkedHashSet<>();
        String cleaned = text.replace("，", " ").replace("。", " ");
        for (String part : cleaned.split("\\s+")) {
            if (part.length() > 1) out.add(part.toLowerCase());
        }
        return out;
    }

    private static Map<String, Object> jsonObject(String raw) {
        String text = raw == null ? "" : raw.strip();
        if (text.startsWith("```")) {
            int nl = text.indexOf('\n');
            text = nl >= 0 ? text.substring(nl + 1) : text;
            int close = text.lastIndexOf("```");
            if (close >= 0) text = text.substring(0, close);
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end < start) return new LinkedHashMap<>();
        try {
            Object value = Json.toJava(Json.MAPPER.readTree(text.substring(start, end + 1)));
            return value instanceof Map<?, ?> ? toMap((Map<?, ?>) value) : new LinkedHashMap<>();
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    public static void validateReview(String reviewer, Map<String, Boolean> checks) {
        if (reviewer == null || reviewer.strip().isEmpty() || checks == null) {
            throw new IllegalArgumentException("Reviewer and all five review checks are required");
        }
        for (String key : REQUIRED_CHECKS) {
            if (!Boolean.TRUE.equals(checks.get(key))) {
                throw new IllegalArgumentException("Reviewer and all five review checks are required");
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> castFlags(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Boolean> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), Boolean.TRUE.equals(e.getValue()));
            return out;
        }
        return new LinkedHashMap<>();
    }

    private static Map<String, Object> toMap(Object value) {
        return Json.toMap(value);
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String tail(String text, int max) {
        return text.length() <= max ? text : text.substring(text.length() - max);
    }

    public static class KeyNotFoundException extends RuntimeException {
        public KeyNotFoundException(String message) {
            super(message);
        }
    }
}
