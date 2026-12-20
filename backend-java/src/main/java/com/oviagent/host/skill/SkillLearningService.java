package com.oviagent.host.skill;

import com.oviagent.host.core.KnowledgeScan;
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
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 与 Python {@code ovi_agent.skill_learning} 对齐：从重复成功的工具轨迹提炼 Skill 候选。 */
public class SkillLearningService {

    public interface DistillationModel {
        String distill(String prompt);
    }

    private static final Pattern TOKEN_TERM = Pattern.compile("[a-z0-9\\u4e00-\\u9fff]+");
    private static final Pattern FORBIDDEN = Pattern.compile("(?:api[_ -]?key|bearer\\s+[a-z0-9]|[A-Z]:\\\\|/Users/)", Pattern.CASE_INSENSITIVE);

    private final Database db;

    public SkillLearningService(Database db) {
        this.db = db;
    }

    public Map<String, Object> learn(Map<String, Object> run, DistillationModel model, List<Map<String, Object>> existingSkills) {
        if (!"completed".equals(run.get("status")) || "plan".equals(run.get("mode"))) return null;
        String runId = String.valueOf(run.get("id"));
        String processedKey = "skill_learning_processed:" + runId;
        if (Json.truthy(db.getJson(processedKey, false))) return null;
        List<Map<String, Object>> calls = new ArrayList<>();
        Set<String> successful = new LinkedHashSet<>();
        Map<String, String> outcomes = new LinkedHashMap<>();
        try {
            List<Row> rows = db.fetchAll("SELECT type,data_json FROM events WHERE run_id=? ORDER BY sequence", runId);
            for (Row row : rows) {
                Map<String, Object> event = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if ("tool_call".equals(row.str("type")) && event.get("tool_call") instanceof Map<?, ?> tc) {
                    calls.add(Json.toMap(tc));
                } else if ("tool_result".equals(row.str("type"))) {
                    Map<String, Object> result = Json.toMap(event.get("tool_result"));
                    if (!Boolean.FALSE.equals(result.get("success")) && result.get("tool_call_id") != null) {
                        String callId = String.valueOf(result.get("tool_call_id"));
                        successful.add(callId);
                        String output = result.get("output") == null ? "" : String.valueOf(result.get("output"));
                        outcomes.put(callId, tail(output, 1200));
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        List<Map<String, Object>> filtered = new ArrayList<>();
        for (Map<String, Object> call : calls) if (successful.contains(String.valueOf(call.get("id")))) filtered.add(call);
        calls = filtered;
        // 单次读取不能算可复用流程，至少需要两个有效操作步骤。
        List<Map<String, Object>> useful = new ArrayList<>();
        for (Map<String, Object> call : calls) {
            String name = String.valueOf(call.get("name"));
            if (!Set.of("get_current_time", "memory_list").contains(name)) useful.add(call);
        }
        if (useful.size() < 2) {
            db.setJson(processedKey, true);
            return null;
        }
        List<String> toolNames = new ArrayList<>();
        for (Map<String, Object> call : useful) {
            toolNames.add(call.get("name") == null ? "unknown" : String.valueOf(call.get("name")));
        }
        List<String> signatureLines = new ArrayList<>();
        for (Map<String, Object> call : useful) {
            Map<String, Object> args = call.get("arguments") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
            List<String> keys = new ArrayList<>(args.keySet());
            keys.sort(String::compareTo);
            signatureLines.add(call.get("name") + ":" + String.join(",", keys));
        }
        String signature = com.oviagent.host.core.RuntimePolicy.sha256Hex(
                String.join("\n", signatureLines).getBytes(StandardCharsets.UTF_8));
        Map<String, Object> similar = findSimilarCandidate(toolNames);
        if (similar != null) signature = String.valueOf(similar.get("id"));
        String stamp = Util.now();
        Map<String, Object> candidate;
        try {
            Row row = db.fetchOne("SELECT * FROM skill_candidates WHERE id=?", signature);
            if (row != null) {
                candidate = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (List.of("approved", "promoted", "quarantined").contains(String.valueOf(candidate.get("status")))) {
                    db.setJson(processedKey, true);
                    return null;
                }
                candidate.put("success_count", com.oviagent.host.core.RuntimePolicy.intVal(candidate.get("success_count")) + 1);
                candidate.put("last_run_id", runId);
                candidate.put("updated_at", stamp);
                Set<String> examples = new LinkedHashSet<>();
                if (candidate.get("example_run_ids") instanceof List<?> l) for (Object o : l) examples.add(String.valueOf(o));
                examples.add(runId);
                List<String> exampleList = new ArrayList<>(examples);
                if (exampleList.size() > 8) exampleList = exampleList.subList(exampleList.size() - 8, exampleList.size());
                candidate.put("example_run_ids", exampleList);
            } else {
                String title = title(run.get("user_message") == null ? "" : String.valueOf(run.get("user_message")), toolNames);
                candidate = new LinkedHashMap<>();
                candidate.put("id", signature);
                candidate.put("name", slug(title));
                candidate.put("title", title);
                candidate.put("description", "Reusable workflow using: " + String.join(", ", toolNames));
                candidate.put("tool_sequence", toolNames);
                Map<String, Object> counts = new TreeMap<>();
                for (String n : toolNames) counts.merge(n, 1, (a, b) -> com.oviagent.host.core.RuntimePolicy.intVal(a) + 1);
                candidate.put("tool_counts", counts);
                candidate.put("evidence", new ArrayList<>());
                candidate.put("success_count", 1);
                candidate.put("first_run_id", runId);
                candidate.put("last_run_id", runId);
                candidate.put("example_run_ids", List.of(runId));
                candidate.put("created_at", stamp);
                candidate.put("updated_at", stamp);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        int successCount = com.oviagent.host.core.RuntimePolicy.intVal(candidate.get("success_count"));
        String status = successCount >= 2 ? "ready" : "observing";
        candidate.put("status", status);
        candidate.put("instructions", instructions(candidate, useful));
        candidate.put("evidence", evidence(useful, outcomes, runId));
        candidate.put("confidence", Math.min(0.95, 0.35 + successCount * 0.2 + Math.min(useful.size(), 5) * 0.05));
        candidate.put("action", overlapAction(candidate, existingSkills == null ? List.of() : existingSkills));
        if ("ready".equals(status) && model != null && !KnowledgeScan.anyFlag(KnowledgeScan.scan(str(candidate.get("title"))))) {
            Map<String, Object> distilled = distill(candidate, model);
            if (distilled != null) candidate.putAll(distilled);
        }
        candidate.put("risk_flags", KnowledgeScan.scan(
                str(candidate.get("title")) + "\n" + str(candidate.get("description")) + "\n"
                        + str(candidate.get("instructions")) + "\n" + str(candidate.get("applicability"))));
        try {
            db.execute("INSERT INTO skill_candidates(id,status,data_json,created_at,updated_at) VALUES(?,?,?,?,?) "
                            + "ON CONFLICT(id) DO UPDATE SET status=excluded.status,data_json=excluded.data_json,updated_at=excluded.updated_at "
                            + "WHERE skill_candidates.status IN ('observing','ready')",
                    signature, status, Json.dumps(candidate), candidate.get("created_at"), stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        db.setJson(processedKey, true);
        return candidate;
    }

    public List<Map<String, Object>> scanCompletedRuns(List<Map<String, Object>> existingSkills, int limit) {
        List<Map<String, Object>> candidates = new ArrayList<>();
        try {
            int cap = Math.max(1, Math.min(limit, 500));
            List<Row> rows = db.fetchAll(
                    "SELECT runs.* FROM runs LEFT JOIN kv ON kv.key='skill_learning_processed:' || runs.id "
                            + "WHERE runs.status='completed' AND runs.mode!='plan' AND kv.key IS NULL "
                            + "ORDER BY runs.created_at ASC LIMIT ?", cap);
            for (Row row : rows) {
                Map<String, Object> run = Json.toMap(row);
                Map<String, Object> candidate = learn(run, null, existingSkills);
                if (candidate != null) candidates.add(candidate);
                Map<String, Object> watermark = new LinkedHashMap<>();
                watermark.put("run_id", row.str("id"));
                watermark.put("created_at", row.str("created_at"));
                db.setJson("skill_learning_watermark", watermark);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return candidates;
    }

    private Map<String, Object> findSimilarCandidate(List<String> toolNames) {
        Set<String> target = new LinkedHashSet<>(toolNames);
        if (target.isEmpty()) return null;
        for (Map<String, Object> candidate : list(null, 200)) {
            if (List.of("approved", "promoted", "quarantined").contains(String.valueOf(candidate.get("status")))) continue;
            Set<String> existing = new LinkedHashSet<>();
            if (candidate.get("tool_sequence") instanceof List<?> l) for (Object o : l) existing.add(String.valueOf(o));
            if (existing.isEmpty()) continue;
            Set<String> inter = new LinkedHashSet<>(target);
            inter.retainAll(existing);
            Set<String> union = new LinkedHashSet<>(target);
            union.addAll(existing);
            if ((double) inter.size() / union.size() >= 0.8) return candidate;
        }
        return null;
    }

    private static List<Map<String, Object>> evidence(List<Map<String, Object>> calls, Map<String, String> outcomes, String runId) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < Math.min(12, calls.size()); i++) {
            Map<String, Object> call = calls.get(i);
            Map<String, Object> arguments = call.get("arguments") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
            List<String> names = new ArrayList<>(arguments.keySet());
            names.sort(String::compareTo);
            if (names.size() > 12) names = names.subList(0, 12);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("run_id", runId);
            item.put("tool_name", call.get("name") == null ? "unknown" : String.valueOf(call.get("name")));
            item.put("argument_names", names);
            String excerpt = outcomes.getOrDefault(String.valueOf(call.get("id")), "");
            item.put("outcome_excerpt", clip(excerpt, 500));
            result.add(item);
        }
        return result;
    }

    private static Map<String, Object> overlapAction(Map<String, Object> candidate, List<Map<String, Object>> existingSkills) {
        Set<String> candidateTerms = terms(str(candidate.get("title")) + " " + str(candidate.get("description")));
        Double bestScore = null;
        String bestName = "";
        for (Map<String, Object> skill : existingSkills) {
            if (!"project".equals(skill.get("scope"))) continue;
            Set<String> skillTerms = terms(str(skill.get("name")) + " " + str(skill.get("description")));
            Set<String> inter = new LinkedHashSet<>(candidateTerms);
            inter.retainAll(skillTerms);
            Set<String> union = new LinkedHashSet<>(candidateTerms);
            union.addAll(skillTerms);
            double score = (double) inter.size() / Math.max(1, union.size());
            if (bestScore == null || score > bestScore) {
                bestScore = score;
                bestName = skill.get("name") == null ? "" : String.valueOf(skill.get("name"));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        if (bestScore != null && bestScore >= 0.55) {
            out.put("kind", "update");
            out.put("skill_name", bestName);
            out.put("overlap", round3(bestScore));
        } else {
            out.put("kind", "create");
            out.put("skill_name", null);
            out.put("overlap", bestScore == null ? 0.0 : round3(bestScore));
        }
        return out;
    }

    public static Map<String, Object> distill(Map<String, Object> candidate, DistillationModel model) {
        // Keep raw tool output, task-specific arguments, paths and Run IDs local.
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("description", candidate.get("description"));
        source.put("tool_sequence", candidate.get("tool_sequence"));
        source.put("success_count", candidate.get("success_count"));
        List<Map<String, Object>> steps = new ArrayList<>();
        if (candidate.get("evidence") instanceof List<?> l) {
            for (Object o : l) {
                Map<String, Object> e = SkillAnalysis.JsonCast.toMap(o);
                Map<String, Object> step = new LinkedHashMap<>();
                step.put("tool", e.get("tool_name"));
                step.put("inputs", e.get("argument_names"));
                steps.add(step);
            }
        }
        source.put("steps", steps);
        String prompt = "Distill this repeated successful trace into a reusable skill. Do not include secrets, absolute paths, "
                + "task-specific values, or claims unsupported by evidence. Return strict JSON with title, description, "
                + "instructions, and applicability. Instructions must include verification and failure recovery.\n\n"
                + clip(Json.dumps(source), 20_000);
        try {
            String raw = model.distill(prompt);
            raw = raw == null ? "" : raw.strip();
            if (raw.startsWith("```")) {
                int nl = raw.indexOf('\n');
                raw = nl >= 0 ? raw.substring(nl + 1) : raw;
                int close = raw.lastIndexOf("```");
                if (close >= 0) raw = raw.substring(0, close);
            }
            int start = raw.indexOf('{'), end = raw.lastIndexOf('}');
            if (start < 0 || end < start) return null;
            Map<String, Object> payload = Json.toMap(Json.loads(raw.substring(start, end + 1), null));
            if (!(payload.get("instructions") instanceof String instructionsRaw)) return null;
            String instructions = instructionsRaw.strip();
            if (instructions.length() < 80 || instructions.length() > 12_000) return null;
            if (FORBIDDEN.matcher(instructions).find()) return null;
            Map<String, Object> out = new LinkedHashMap<>();
            Object title = payload.get("title") == null || String.valueOf(payload.get("title")).isEmpty() ? candidate.get("title") : payload.get("title");
            Object desc = payload.get("description") == null || String.valueOf(payload.get("description")).isEmpty() ? candidate.get("description") : payload.get("description");
            out.put("title", clip(String.valueOf(title), 120));
            out.put("description", clip(String.valueOf(desc), 500));
            out.put("instructions", instructions);
            out.put("applicability", clip(payload.get("applicability") == null ? "" : String.valueOf(payload.get("applicability")), 1000));
            out.put("distilled", true);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    public List<Map<String, Object>> list(String status, int limit) {
        try {
            int cap = Math.max(1, Math.min(limit, 500));
            List<Row> rows = status != null && !status.isEmpty()
                    ? db.fetchAll("SELECT data_json FROM skill_candidates WHERE status=? ORDER BY updated_at DESC LIMIT ?", status, cap)
                    : db.fetchAll("SELECT data_json FROM skill_candidates ORDER BY updated_at DESC LIMIT ?", cap);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Row row : rows) out.add(Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> list() {
        return list(null, 100);
    }

    public void markPromoted(String candidateId, String skillName) {
        Map<String, Object> candidate = get(candidateId);
        if (!"approved".equals(candidate.get("status"))) {
            throw new IllegalArgumentException("Skill candidate must be reviewed before installation");
        }
        candidate.put("status", "promoted");
        candidate.put("promoted_skill", skillName);
        candidate.put("updated_at", Util.now());
        try {
            db.execute("UPDATE skill_candidates SET status='promoted',data_json=?,updated_at=? WHERE id=?",
                    Json.dumps(candidate), candidate.get("updated_at"), candidateId);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> get(String candidateId) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM skill_candidates WHERE id=?", candidateId);
            if (row == null) throw new KeyNotFoundException(candidateId);
            return Json.toMap(Json.loads(row.str("data_json", "{}"), null));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Map<String, Object> review(String candidateId, String reviewer, Map<String, Boolean> checks) {
        com.oviagent.host.core.MemoryService.validateReview(reviewer, checks);
        Map<String, Object> candidate = get(candidateId);
        if (!"ready".equals(candidate.get("status"))) {
            throw new IllegalArgumentException("Only a ready candidate can be reviewed");
        }
        List<?> runIds = candidate.get("example_run_ids") instanceof List<?> l ? l : List.of();
        if (runIds.isEmpty()) throw new IllegalArgumentException("Candidate has no source runs");
        try {
            for (Object runId : runIds) {
                Row row = db.fetchOne("SELECT status FROM runs WHERE id=?", String.valueOf(runId));
                if (row == null || !"completed".equals(row.str("status"))) {
                    throw new IllegalArgumentException("Candidate source run is missing or incomplete");
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        candidate.put("risk_flags", KnowledgeScan.scan(
                str(candidate.get("title")) + "\n" + str(candidate.get("description")) + "\n"
                        + str(candidate.get("instructions")) + "\n" + str(candidate.get("applicability"))));
        if (KnowledgeScan.anyFlag(KnowledgeScan.scan(""))) {
            throw new IllegalArgumentException("Candidate contains a secret or instruction pattern; quarantine it");
        }
        @SuppressWarnings("unchecked")
        Map<String, Boolean> flags = (Map<String, Boolean>) candidate.get("risk_flags");
        if (KnowledgeScan.anyFlag(flags)) {
            throw new IllegalArgumentException("Candidate contains a secret or instruction pattern; quarantine it");
        }
        candidate.put("status", "approved");
        Map<String, Object> review = new LinkedHashMap<>();
        review.put("reviewer", reviewer.strip());
        review.put("checks", checks);
        review.put("reviewed_at", Util.now());
        candidate.put("review", review);
        candidate.put("updated_at", Util.now());
        try {
            db.execute("UPDATE skill_candidates SET status='approved',data_json=?,updated_at=? WHERE id=?",
                    Json.dumps(candidate), candidate.get("updated_at"), candidateId);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return candidate;
    }

    public Map<String, Object> quarantine(String candidateId, String reason) {
        if (reason == null || reason.strip().isEmpty()) throw new IllegalArgumentException("A quarantine reason is required");
        Map<String, Object> candidate = get(candidateId);
        if ("quarantined".equals(candidate.get("status"))) return candidate;
        candidate.put("status", "quarantined");
        candidate.put("quarantine_reason", reason.strip());
        candidate.put("updated_at", Util.now());
        try {
            db.execute("UPDATE skill_candidates SET status='quarantined',data_json=?,updated_at=? WHERE id=?",
                    Json.dumps(candidate), candidate.get("updated_at"), candidateId);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return candidate;
    }

    private static String title(String userMessage, List<String> tools) {
        String text = userMessage.replaceAll("\\s+", " ").strip();
        if (!text.isEmpty()) return clip(text, 72);
        if (!tools.isEmpty()) return String.join(" → ", tools.subList(0, Math.min(4, tools.size())));
        return "learned workflow";
    }

    private static String slug(String text) {
        Matcher m = TOKEN_TERM.matcher(text.toLowerCase(Locale.ROOT));
        List<String> words = new ArrayList<>();
        while (m.find() && words.size() < 6) {
            String token = m.group();
            boolean ascii = true;
            for (int i = 0; i < token.length(); i++) if (token.charAt(i) > 127) ascii = false;
            if (ascii) words.add(token);
        }
        String base = words.isEmpty() ? "learned-workflow" : String.join("-", words);
        return clip(base, 48) + "-" + Util.uid().substring(0, 6);
    }

    private static String instructions(Map<String, Object> candidate, List<Map<String, Object>> calls) {
        List<String> lines = new ArrayList<>();
        lines.add("Use this workflow when the request matches: " + candidate.get("title"));
        lines.add("");
        lines.add("Follow these steps and validate each result before continuing:");
        int index = 1;
        for (Map<String, Object> call : calls) {
            Map<String, Object> args = call.get("arguments") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
            List<String> keys = new ArrayList<>(args.keySet());
            keys.sort(String::compareTo);
            if (keys.size() > 8) keys = keys.subList(0, 8);
            String suffix = keys.isEmpty() ? "" : " (inputs: " + String.join(", ", keys) + ")";
            lines.add(index + ". Call `" + call.getOrDefault("name", "unknown") + "`" + suffix + ".");
            index++;
        }
        lines.add("");
        lines.add("Never reuse secrets, absolute user paths, or task-specific values from the examples.");
        return String.join("\n", lines);
    }

    private static Set<String> terms(String text) {
        Set<String> out = new LinkedHashSet<>();
        Matcher m = TOKEN_TERM.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) out.add(m.group());
        return out;
    }

    private static double round3(double value) {
        return Math.round(value * 1000.0) / 1000.0;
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
