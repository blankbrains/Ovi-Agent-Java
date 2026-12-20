package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 与 Python {@code ovi_agent.tasks} 对齐：持久化任务目标、步骤与规格版本。 */
public class TaskService {

    public static final Set<String> TASK_STATUSES = Set.of("pending", "active", "blocked", "completed", "cancelled");
    public static final Set<String> STEP_STATUSES = Set.of("pending", "in_progress", "completed", "blocked", "skipped");

    private final Database db;

    public TaskService(Database db) {
        this.db = db;
    }

    public List<Map<String, Object>> list(int limit, String status, String conversationId) {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM tasks ORDER BY updated_at DESC LIMIT ?", limit);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> task = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (status != null && !status.equals(task.get("status"))) continue;
                if (conversationId != null && !conversationId.equals(task.get("owner_conversation_id"))) continue;
                out.add(task);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> list(int limit) {
        return list(limit, null, null);
    }

    public Map<String, Object> get(String taskId) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM tasks WHERE id=?", taskId);
            if (row == null) throw new KeyNotFoundException("task not found");
            return Json.toMap(Json.loads(row.str("data_json", "{}"), null));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> create(String title, String goal, String description, List<Map<String, Object>> steps,
                                      List<Object> constraints, List<Object> successCriteria,
                                      String conversationId, String runId, String status) {
        // 任务规格单独记录版本，便于后续判断 Run 绑定的是哪一版目标。
        if (!TASK_STATUSES.contains(status)) throw new IllegalArgumentException("invalid task status");
        String stamp = Util.now();
        List<Map<String, Object>> normalizedSteps = new ArrayList<>();
        if (steps != null) {
            int index = 1;
            for (Map<String, Object> step : steps) {
                Map<String, Object> normalized = new LinkedHashMap<>();
                normalized.put("id", step.get("id") != null ? String.valueOf(step.get("id")) : Util.uid());
                Object stepTitle = step.get("title");
                normalized.put("title", stepTitle != null && !String.valueOf(stepTitle).isEmpty() ? String.valueOf(stepTitle) : "Step " + index);
                normalized.put("description", step.get("description") == null ? "" : String.valueOf(step.get("description")));
                normalized.put("status", step.get("status") == null ? "pending" : String.valueOf(step.get("status")));
                normalized.put("result", step.get("result"));
                normalized.put("updated_at", stamp);
                normalizedSteps.add(normalized);
                index++;
            }
        }
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("id", Util.uid());
        String cleanedTitle = clip((title == null ? "" : title).strip(), 160);
        task.put("title", cleanedTitle.isEmpty() ? "Task" : cleanedTitle);
        task.put("description", description == null ? "" : description.strip());
        task.put("goal", goal == null ? "" : goal.strip());
        task.put("status", status);
        task.put("priority", "normal");
        task.put("constraints", cleanStrings(constraints));
        task.put("success_criteria", cleanStrings(successCriteria));
        task.put("state", new ArrayList<>());
        task.put("key_facts", new ArrayList<>());
        task.put("steps", normalizedSteps);
        task.put("owner_conversation_id", conversationId);
        List<String> runIds = new ArrayList<>();
        if (runId != null) runIds.add(runId);
        task.put("run_ids", runIds);
        task.put("created_at", stamp);
        task.put("updated_at", stamp);
        task.put("completed_at", "completed".equals(status) ? stamp : null);
        task.put("revision", 1);
        task.put("spec_revision", 1);
        task.put("spec_history", new ArrayList<>());
        Map<String, Object> specBindings = new LinkedHashMap<>();
        if (runId != null) specBindings.put(runId, 1);
        task.put("spec_bindings", specBindings);
        try {
            db.execute("INSERT INTO tasks(id,data_json,updated_at) VALUES(?,?,?)", task.get("id"), Json.dumps(task), stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return task;
    }

    public Map<String, Object> create(Map<String, Object> params) {
        List<Map<String, Object>> steps = new ArrayList<>();
        if (params.get("steps") instanceof List<?> l) {
            for (Object o : l) if (o instanceof Map<?, ?> m) steps.add(Json.toMap((Map<?, ?>) m));
        }
        List<Object> constraints = params.get("constraints") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
        List<Object> successCriteria = params.get("success_criteria") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
        return create(str(params.get("title")), str(params.get("goal")), str(params.get("description")), steps,
                constraints, successCriteria,
                params.get("conversation_id") == null ? null : String.valueOf(params.get("conversation_id")),
                params.get("run_id") == null ? null : String.valueOf(params.get("run_id")),
                params.get("status") == null ? "active" : String.valueOf(params.get("status")));
    }

    public Map<String, Object> update(String taskId, Map<String, Object> changes, String runId) {
        Map<String, Object> task = get(taskId);
        for (String key : List.of("goal", "constraints", "success_criteria")) {
            if (changes.containsKey(key)) {
                Object current = task.get(key);
                Object incoming = changes.get(key);
                boolean same = "goal".equals(key) ? str(current).equals(str(incoming)) : String.valueOf(current).equals(String.valueOf(incoming));
                if (!same) throw new IllegalArgumentException("Task Spec changes require explicit user revision");
            }
        }
        for (String key : List.of("title", "description", "priority", "state", "key_facts")) {
            if (changes.containsKey(key)) task.put(key, changes.get(key));
        }
        if (changes.containsKey("status")) {
            String status = String.valueOf(changes.get("status"));
            if (!TASK_STATUSES.contains(status)) throw new IllegalArgumentException("invalid task status");
            task.put("status", status);
            task.put("completed_at", "completed".equals(status) ? Util.now() : null);
        }
        if (changes.containsKey("steps")) {
            task.put("steps", mergeSteps(asList(task.get("steps")), changes.get("steps")));
        }
        if (runId != null) {
            List<Object> runIds = new ArrayList<>(asList(task.get("run_ids")));
            if (!runIds.contains(runId)) {
                runIds.add(runId);
                task.put("run_ids", runIds);
            }
            Map<String, Object> bindings = new LinkedHashMap<>(Json.toMap(task.get("spec_bindings")));
            bindings.putIfAbsent(runId, RuntimePolicy.intVal(task.getOrDefault("spec_revision", 1)));
            task.put("spec_bindings", bindings);
        }
        task.put("revision", RuntimePolicy.intVal(task.get("revision")) + 1);
        task.put("updated_at", Util.now());
        save(task);
        return task;
    }

    public Map<String, Object> reviseSpec(String taskId, Map<String, Object> changes) {
        Map<String, Object> task = get(taskId);
        Set<String> allowed = Set.of("goal", "constraints", "success_criteria");
        if (changes.isEmpty() || !allowed.containsAll(changes.keySet())) {
            throw new IllegalArgumentException("Only goal, constraints and success_criteria may be revised");
        }
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("revision", task.getOrDefault("spec_revision", 1));
        snapshot.put("goal", task.getOrDefault("goal", ""));
        snapshot.put("constraints", task.getOrDefault("constraints", new ArrayList<>()));
        snapshot.put("success_criteria", task.getOrDefault("success_criteria", new ArrayList<>()));
        snapshot.put("replaced_at", Util.now());
        for (Map.Entry<String, Object> e : changes.entrySet()) {
            String key = e.getKey();
            Object value = e.getValue();
            if (!"goal".equals(key)) {
                if (!(value instanceof List<?>)) throw new IllegalArgumentException(key + " must be a list");
                task.put(key, cleanStrings((List<?>) value));
            } else {
                task.put(key, String.valueOf(value).strip());
            }
        }
        List<Object> history = new ArrayList<>(asList(task.get("spec_history")));
        history.add(snapshot);
        task.put("spec_history", history);
        task.put("spec_revision", RuntimePolicy.intVal(task.get("spec_revision")) + 1);
        task.put("revision", RuntimePolicy.intVal(task.get("revision")) + 1);
        task.put("updated_at", Util.now());
        save(task);
        return task;
    }

    public Map<String, Object> decide(String taskId, boolean accepted) {
        Map<String, Object> task = get(taskId);
        if (!"pending".equals(task.get("status"))) {
            throw new IllegalArgumentException("task plan is already resolved");
        }
        task.put("status", accepted ? "active" : "cancelled");
        task.put("updated_at", Util.now());
        task.put("revision", RuntimePolicy.intVal(task.get("revision")) + 1);
        save(task);
        return task;
    }

    public String activeContext(String conversationId, String runId) {
        List<Map<String, Object>> tasks = list(100);
        List<Map<String, Object>> active = new ArrayList<>();
        for (Map<String, Object> task : tasks) {
            if (!Set.of("active", "blocked").contains(String.valueOf(task.get("status")))) continue;
            if (conversationId != null && !conversationId.equals(task.get("owner_conversation_id"))) continue;
            active.add(task);
        }
        if (active.isEmpty()) return "";
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> task : active.subList(0, Math.min(3, active.size()))) {
            boolean changed = false;
            if (runId != null) {
                List<Object> runIds = new ArrayList<>(asList(task.get("run_ids")));
                if (!runIds.contains(runId)) {
                    runIds.add(runId);
                    task.put("run_ids", runIds);
                    changed = true;
                }
                Map<String, Object> bindings = new LinkedHashMap<>(Json.toMap(task.get("spec_bindings")));
                if (!bindings.containsKey(runId)) {
                    bindings.put(runId, RuntimePolicy.intVal(task.getOrDefault("spec_revision", 1)));
                    task.put("spec_bindings", bindings);
                    changed = true;
                }
            }
            if (changed) {
                task.put("updated_at", Util.now());
                save(task);
            }
            int specRevision = RuntimePolicy.intVal(task.getOrDefault("spec_revision", 1));
            int boundRevision = specRevision;
            if (runId != null) {
                Map<String, Object> bindings = Json.toMap(task.get("spec_bindings"));
                if (bindings.containsKey(runId)) boundRevision = RuntimePolicy.intVal(bindings.get(runId));
            }
            Map<String, Object> spec = task;
            if (boundRevision != specRevision) {
                spec = task;
                for (Object entry : asList(task.get("spec_history"))) {
                    if (entry instanceof Map<?, ?> em && RuntimePolicy.intVal(em.get("revision")) == boundRevision) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> casted = (Map<String, Object>) em;
                        spec = casted;
                        break;
                    }
                }
            }
            lines.add("Task " + task.get("id") + ": " + str(task.get("title")) + " [" + task.get("status") + "]\nGoal: " + str(spec.get("goal")));
            if (runId != null) {
                lines.add("Bound run: " + runId + "; Task Spec revision: " + boundRevision);
            }
            for (Object value : asList(spec.get("constraints"))) lines.add("  Constraint: " + value);
            for (Object value : asList(spec.get("success_criteria"))) lines.add("  Success criterion: " + value);
            for (Object value : asList(task.get("key_facts"))) lines.add("  Task fact: " + value);
            for (Object stepObj : asList(task.get("steps"))) {
                if (stepObj instanceof Map<?, ?> step) {
                    lines.add("  - " + step.get("id") + ": " + str(step.get("title")) + " [" + step.get("status") + "] " + str(step.get("result")));
                }
            }
        }
        return String.join("\n", lines);
    }

    private void save(Map<String, Object> task) {
        try {
            db.execute("UPDATE tasks SET data_json=?,updated_at=? WHERE id=?",
                    Json.dumps(task), task.get("updated_at"), task.get("id"));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static List<Map<String, Object>> mergeSteps(List<Object> existingRaw, Object incoming) {
        if (!(incoming instanceof List<?> incomingList)) throw new IllegalArgumentException("steps must be a list");
        List<Map<String, Object>> existing = new ArrayList<>();
        for (Object o : existingRaw) if (o instanceof Map<?, ?> m) existing.add(new LinkedHashMap<>(Json.toMap(m)));
        Map<String, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> step : existing) byId.put(String.valueOf(step.get("id")), step);
        List<Map<String, Object>> result = new ArrayList<>(existing);
        int index = 1;
        for (Object raw : incomingList) {
            if (!(raw instanceof Map<?, ?> um)) throw new IllegalArgumentException("each step must be an object");
            Map<String, Object> update = Json.toMap(um);
            String stepId = update.get("id") == null ? "" : String.valueOf(update.get("id"));
            if (!stepId.isEmpty() && byId.containsKey(stepId)) {
                Map<String, Object> target = byId.get(stepId);
                if (update.containsKey("status") && !STEP_STATUSES.contains(String.valueOf(update.get("status")))) {
                    throw new IllegalArgumentException("invalid step status");
                }
                for (String key : List.of("title", "description", "status", "result")) {
                    if (update.containsKey(key)) target.put(key, update.get(key));
                }
                target.put("updated_at", Util.now());
                for (int pos = 0; pos < result.size(); pos++) {
                    if (stepId.equals(String.valueOf(result.get(pos).get("id")))) {
                        result.set(pos, target);
                        break;
                    }
                }
            } else {
                String status = update.get("status") == null ? "pending" : String.valueOf(update.get("status"));
                if (!STEP_STATUSES.contains(status)) throw new IllegalArgumentException("invalid step status");
                Map<String, Object> created = new LinkedHashMap<>();
                created.put("id", stepId.isEmpty() ? Util.uid() : stepId);
                Object title = update.get("title");
                created.put("title", title != null && !String.valueOf(title).isEmpty() ? String.valueOf(title) : "Step " + index);
                created.put("description", update.get("description") == null ? "" : String.valueOf(update.get("description")));
                created.put("status", status);
                created.put("result", update.get("result"));
                created.put("updated_at", Util.now());
                result.add(created);
            }
            index++;
        }
        return result;
    }

    private static List<Object> asList(Object value) {
        return value instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
    }

    private static List<Object> cleanStrings(List<?> values) {
        List<Object> out = new ArrayList<>();
        if (values == null) return out;
        for (Object v : values) {
            String s = String.valueOf(v).strip();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String clip(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }

    public static class KeyNotFoundException extends RuntimeException {
        public KeyNotFoundException(String message) {
            super(message);
        }
    }
}
