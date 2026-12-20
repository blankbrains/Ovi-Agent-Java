package com.oviagent.host.skill;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** 与 Python {@code ovi_agent.skill_dataset} 对齐：从真实 Run 重建可重放 Case、fingerprint、防泄漏。 */
public final class SkillDataset {

    private static final Pattern SENSITIVE = Pattern.compile(
            "[\\w.+-]+@[\\w.-]+\\.[a-z]{2,}|(?<!\\d)1[3-9]\\d{9}(?!\\d)|(?i:password|authorization|api[_-]?key|cookie|access[_-]?token)");

    private static final Map<String, java.util.function.UnaryOperator<String>> TRANSFORMS = new LinkedHashMap<>();

    static {
        TRANSFORMS.put("upper", String::toUpperCase);
        TRANSFORMS.put("lower", String::toLowerCase);
        TRANSFORMS.put("strip", String::strip);
        TRANSFORMS.put("sorted_lines", s -> {
            String[] lines = s.split("\n", -1);
            java.util.Arrays.sort(lines);
            return String.join("\n", lines);
        });
    }

    private SkillDataset() {}

    public static boolean supportsTransform(String name) {
        return name != null && TRANSFORMS.containsKey(name);
    }

    public static class Automation {
        public boolean enabled = false;
        public String transform = "";
        public String inputPath = "";
        public String outputPath = "";

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("enabled", enabled);
            m.put("transform", transform);
            m.put("input_path", inputPath);
            m.put("output_path", outputPath);
            return m;
        }

        public static Automation fromMap(Map<String, Object> raw) {
            Automation a = new Automation();
            if (raw == null) return a;
            a.enabled = Boolean.TRUE.equals(raw.get("enabled"));
            a.transform = raw.get("transform") == null ? "" : String.valueOf(raw.get("transform"));
            a.inputPath = raw.get("input_path") == null ? "" : String.valueOf(raw.get("input_path"));
            a.outputPath = raw.get("output_path") == null ? "" : String.valueOf(raw.get("output_path"));
            return a;
        }
    }

    public static void checkText(String text) {
        SkillTrials.safeText(text);
        if (text != null && SENSITIVE.matcher(text).find()) throw new IllegalArgumentException("Sensitive trace");
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> reconstruct(Database db, String rid, Automation rule, Map<String, Object> correction, boolean confirmed) {
        try {
            Row run = db.fetchOne("SELECT * FROM runs WHERE id=?", rid);
            if (run == null || !"normal".equals(run.str("mode"))
                    || !List.of("completed", "failed").contains(run.str("status"))
                    || (run.str("recovered_from_run_id") != null && !run.str("recovered_from_run_id").isEmpty())) {
                throw new IllegalArgumentException("Not a replayable Run");
            }
            List<Row> events = db.fetchAll(
                    "SELECT data_json FROM events WHERE run_id=? AND type IN "
                            + "('model_request','tool_call','tool_result','agent_completed') ORDER BY sequence", rid);
            String text = run.str("user_message");
            Map<String, Object> files = new LinkedHashMap<>();
            Map<String, Object> writes = new LinkedHashMap<>();
            String finalContent = "";
            Map<String, Object> schemas = new LinkedHashMap<>();
            Map<String, Map<String, Object>> pending = new LinkedHashMap<>();
            Map<String, Map<String, Object>> recordings = new LinkedHashMap<>();
            for (Row row : events) {
                Map<String, Object> event = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                String type = String.valueOf(event.get("type"));
                if ("model_request".equals(type)) {
                    Map<String, Object> request = Json.toMap(event.get("request"));
                    if (request.get("tools") instanceof List<?> tools) {
                        for (Object t : tools) {
                            if (t instanceof Map<?, ?> tm && tm.get("function") instanceof Map<?, ?> fn) {
                                String name = String.valueOf(fn.get("name"));
                                schemas.put(name, fn.get("parameters") == null ? new LinkedHashMap<>() : fn.get("parameters"));
                            }
                        }
                    }
                }
                if ("agent_completed".equals(type)) {
                    Map<String, Object> message = Json.toMap(event.get("message"));
                    finalContent = message.get("content") == null ? "" : String.valueOf(message.get("content"));
                }
                if ("tool_call".equals(type)) {
                    Map<String, Object> call = Json.toMap(event.get("tool_call"));
                    pending.put(String.valueOf(call.get("id")), call);
                }
                if (!"tool_result".equals(type)) continue;
                Map<String, Object> result = Json.toMap(event.get("tool_result"));
                String callId = String.valueOf(result.get("tool_call_id"));
                Map<String, Object> call = pending.remove(callId);
                if (call == null) throw new IllegalArgumentException("Incomplete tool round");
                String name = String.valueOf(call.get("name"));
                Map<String, Object> args = Json.toMap(call.get("arguments"));
                if (Set.of("tool_catalog", "skill_read", "list_files").contains(name)) continue;
                if (!Set.of("read_file", "write_file").contains(name) && !name.startsWith("mcp__")) {
                    throw new IllegalArgumentException("Unrecorded side effect or unsupported tool");
                }
                if (Boolean.FALSE.equals(result.get("success")) || "Denied by user".equals(result.get("output"))) continue;
                String out = result.get("output") == null ? "" : String.valueOf(result.get("output"));
                if ("read_file".equals(name)) {
                    String path = String.valueOf(args.get("path"));
                    if (!writes.containsKey(path)) {
                        Object existing = files.putIfAbsent(path, out);
                        if (existing != null && !existing.equals(out)) throw new IllegalArgumentException("Input changed during trace");
                    }
                } else if ("write_file".equals(name)) {
                    writes.put(String.valueOf(args.get("path")), args.get("content"));
                } else {
                    String key = SkillTrials.fingerprint(List.of(name, args));
                    Map<String, Object> record = new LinkedHashMap<>();
                    record.put("tool", name);
                    record.put("arguments", args);
                    record.put("response", Json.toJava(Json.loads(out, null)));
                    record.put("schema_", schemas.containsKey(name) ? schemas.get(name) : new LinkedHashMap<>());
                    Map<String, Object> prior = recordings.putIfAbsent(key, record);
                    if (prior != null && !prior.equals(record)) throw new IllegalArgumentException("Non-deterministic recording");
                }
            }
            if (!pending.isEmpty()) throw new IllegalArgumentException("Incomplete tool round");
            Map<String, Object> oracle;
            if (correction != null && !correction.isEmpty()) {
                for (String key : correction.keySet()) {
                    if (!Set.of("expected_files", "expected_answer").contains(key)) {
                        throw new IllegalArgumentException("Only expected results may be supplied");
                    }
                }
                oracle = correction;
            } else if (confirmed && "completed".equals(run.str("status"))) {
                oracle = new LinkedHashMap<>();
                if (!writes.isEmpty()) oracle.put("expected_files", writes);
                else oracle.put("expected_answer", finalContent);
            } else if (TRANSFORMS.containsKey(rule.transform) && files.containsKey(rule.inputPath)) {
                oracle = new LinkedHashMap<>();
                Map<String, Object> expected = new LinkedHashMap<>();
                expected.put(rule.outputPath, TRANSFORMS.get(rule.transform).apply(String.valueOf(files.get(rule.inputPath))));
                oracle.put("expected_files", expected);
            } else {
                throw new IllegalArgumentException("Independent oracle required");
            }
            Map<String, Object> caseData = new LinkedHashMap<>();
            caseData.put("id", "run-" + SkillTrials.fingerprint(rid).substring(0, 16));
            caseData.put("prompt", text);
            caseData.put("split", "dev");
            caseData.put("files", files);
            caseData.put("recordings", new ArrayList<>(recordings.values()));
            caseData.put("family", recordings.isEmpty() ? "files" : "mcp");
            caseData.putAll(oracle);
            caseData = SkillTrials.validateCase(caseData);
            checkText(Json.dumps(caseData));
            return caseData;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Assign previously unseen verified tasks before exposing development diagnostics. */
    public static Map<String, Object> assemble(Database db, String name, List<Map<String, Object>> samples, Automation rule) {
        Map<String, Integer> rejected = new LinkedHashMap<>();
        Map<String, List<Map.Entry<String, Map<String, Object>>>> buckets = new LinkedHashMap<>();
        buckets.put("fresh", new ArrayList<>());
        buckets.put("dev", new ArrayList<>());
        Set<String> used = new LinkedHashSet<>();
        Set<String> sourceIds = new LinkedHashSet<>();
        try {
            for (Row row : db.fetchAll("SELECT data_json FROM skill_candidates")) {
                Map<String, Object> candidate = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (candidate.get("example_run_ids") instanceof List<?> l) for (Object o : l) sourceIds.add(String.valueOf(o));
                if (candidate.get("first_run_id") != null) sourceIds.add(String.valueOf(candidate.get("first_run_id")));
            }
            for (Row row : db.fetchAll("SELECT data_json FROM skill_experiments WHERE name=?", name)) {
                Map<String, Object> job = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                Map<String, Object> obs = Json.toMap(job.get("observations"));
                if (obs.get("run_ids") instanceof List<?> l) for (Object o : l) sourceIds.add(String.valueOf(o));
            }
            for (Map<String, Object> sample : samples) {
                String rid = String.valueOf(sample.get("run_id"));
                boolean schemaChanged = false;
                if (sample.get("diagnosis") instanceof List<?> l) {
                    for (Object o : l) if (o instanceof Map<?, ?> d && "schema_changed".equals(d.get("category"))) schemaChanged = true;
                }
                if (schemaChanged) {
                    rejected.merge("stale_recording", 1, Integer::sum);
                    continue;
                }
                Object approvalRaw = db.getJson("rsi_gold:" + name + ":" + rid, new LinkedHashMap<>());
                Map<String, Object> approval = Json.toMap(approvalRaw);
                Map<String, Object> caseData;
                try {
                    Map<String, Object> correction = approval.get("correction") instanceof Map<?, ?> m ? Json.toMap(m) : null;
                    boolean confirmed = Boolean.TRUE.equals(approval.get("confirmed"));
                    caseData = reconstruct(db, rid, rule, correction, confirmed);
                    if (!approval.isEmpty() && !String.valueOf(approval.get("hash")).equals(SkillTrials.fingerprint(caseData))) {
                        throw new IllegalArgumentException("Trace changed after verification");
                    }
                } catch (RuntimeException e) {
                    rejected.merge("needs_verification_or_unsupported", 1, Integer::sum);
                    continue;
                }
                String key = SkillTrials.caseKey(caseData);
                Row prior = db.fetchOne("SELECT split FROM skill_cases WHERE fingerprint=?", key);
                if (used.contains(key) || (prior != null && "holdout".equals(prior.str("split")))) {
                    rejected.merge("duplicate_or_consumed", 1, Integer::sum);
                    continue;
                }
                used.add(key);
                String pool = (prior != null || sourceIds.contains(rid)) ? "dev" : "fresh";
                buckets.get(pool).add(new java.util.AbstractMap.SimpleEntry<>(rid, caseData));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        List<Map.Entry<String, Map<String, Object>>> fresh = new ArrayList<>(buckets.get("fresh"));
        fresh.sort(Comparator.comparing(e -> SkillTrials.caseKey(e.getValue())));
        // Reserve two learning and one regression cases even for a small initial corpus.
        int n = Math.min(12, Math.min(fresh.size(), Math.max(0, used.size() - 3)));
        List<Map.Entry<String, Map<String, Object>>> learning = new ArrayList<>(buckets.get("dev"));
        learning.addAll(fresh.subList(n, fresh.size()));
        if (learning.size() > 8) learning = new ArrayList<>(learning.subList(0, 8));
        List<Map.Entry<String, Map<String, Object>>> reserved = fresh.subList(0, n);
        List<Map<String, Object>> cases = new ArrayList<>();
        List<String> withheld = new ArrayList<>();
        for (Map.Entry<String, Map<String, Object>> e : reserved) {
            Map<String, Object> c = new LinkedHashMap<>(e.getValue());
            c.put("split", "holdout");
            cases.add(c);
            withheld.add(e.getKey());
        }
        for (int i = 0; i < learning.size(); i++) {
            Map<String, Object> c = new LinkedHashMap<>(learning.get(i).getValue());
            c.put("split", i < 2 || i > 3 ? "dev" : "regression");
            cases.add(c);
            if (i >= 2 && i < 4) withheld.add(learning.get(i).getKey());
        }
        Map<String, Object> suite = new LinkedHashMap<>();
        suite.put("engine", "runtime");
        suite.put("rounds", 2);
        suite.put("repeats", 2);
        suite.put("max_steps", 10);
        suite.put("max_calls", 1600);
        suite.put("cases", cases);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("suite", suite);
        out.put("holdout", n);
        out.put("ready", n >= 8 && learning.size() >= 3);
        out.put("skipped", rejected);
        out.put("withheld", withheld);
        return out;
    }
}
