package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 与 Python {@code ovi_agent.wiki} 对齐：项目 Wiki、来源校验、不可变版本与审核。 */
public class WikiService {

    private static final Pattern TERM = Pattern.compile("[\\w\\u4e00-\\u9fff]+");

    private final Database db;
    private final Path workspace;
    private final String projectId;

    public WikiService(Database db, Path workspace) {
        this.db = db;
        this.workspace = workspace.toAbsolutePath().normalize();
        this.projectId = this.workspace.toString();
    }

    private boolean sourceExists(String sourceType, String sourceRef) {
        // 文件来源必须留在当前工作区内，防止用相对路径引用外部文件。
        if ("manual".equals(sourceType)) return sourceRef != null && !sourceRef.strip().isEmpty();
        if ("run".equals(sourceType)) {
            try {
                return db.fetchOne("SELECT 1 FROM runs WHERE id=?", sourceRef) != null;
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        try {
            Path path = workspace.resolve(sourceRef == null ? "" : sourceRef).toAbsolutePath().normalize();
            if (Files.exists(path)) path = path.toRealPath();
            if (!path.startsWith(workspace)) return false;
            return Files.isRegularFile(path);
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, Object> propose(Map<String, Object> params) {
        String title = str(params.get("title")).strip();
        String summary = str(params.get("summary")).strip();
        String content = str(params.get("content")).strip();
        String sourceType = str(params.get("source_type"));
        String sourceRef = str(params.get("source_ref")).strip();
        String applicability = str(params.get("applicability")).strip();
        String supersedesId = params.get("supersedes_id") == null ? null : String.valueOf(params.get("supersedes_id"));
        if (title.isEmpty() || summary.isEmpty() || content.isEmpty() || sourceRef.isEmpty() || applicability.isEmpty()) {
            throw new IllegalArgumentException("title, summary, content, source_ref and applicability are required");
        }
        if (!List.of("run", "file", "manual").contains(sourceType)) {
            throw new IllegalArgumentException("source_type must be run, file or manual");
        }
        Map<String, Object> previous = (supersedesId != null && !supersedesId.isEmpty()) ? get(supersedesId) : null;
        if (previous != null && !List.of("active", "quarantined").contains(String.valueOf(previous.get("status")))) {
            throw new IllegalArgumentException("Only an active or quarantined entry can be revised");
        }
        String stamp = Util.now();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", Util.uid());
        item.put("project_id", projectId);
        item.put("lineage_id", previous == null ? null : previous.get("lineage_id"));
        item.put("version", previous == null ? 1 : RuntimePolicy.intVal(previous.get("version")) + 1);
        item.put("supersedes_id", supersedesId);
        item.put("title", clip(title, 160));
        item.put("summary", clip(summary, 600));
        item.put("content", content);
        item.put("source_type", sourceType);
        item.put("source_ref", sourceRef);
        item.put("source_verified", sourceExists(sourceType, sourceRef));
        item.put("applicability", clip(applicability, 1000));
        item.put("status", "candidate");
        item.put("risk_flags", KnowledgeScan.scan(title + "\n" + summary + "\n" + content));
        item.put("review", null);
        item.put("created_at", stamp);
        item.put("updated_at", stamp);
        if (item.get("lineage_id") == null) item.put("lineage_id", item.get("id"));
        try {
            db.execute("INSERT INTO wiki_entries(id,project_id,status,data_json,updated_at) VALUES(?,?,?,?,?)",
                    item.get("id"), projectId, "candidate", Json.dumps(item), stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return item;
    }

    public Map<String, Object> get(String entryId) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM wiki_entries WHERE id=? AND project_id=?", entryId, projectId);
            if (row == null) throw new KeyNotFoundException("wiki entry not found");
            return Json.toMap(Json.loads(row.str("data_json", "{}"), null));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> list(String status, int limit) {
        try {
            int cap = Math.max(1, Math.min(limit, 500));
            List<Row> rows = status != null && !status.isEmpty()
                    ? db.fetchAll("SELECT data_json FROM wiki_entries WHERE project_id=? AND status=? ORDER BY updated_at DESC LIMIT ?", projectId, status, cap)
                    : db.fetchAll("SELECT data_json FROM wiki_entries WHERE project_id=? ORDER BY updated_at DESC LIMIT ?", projectId, cap);
            List<Map<String, Object>> out = new ArrayList<>();
            for (Row row : rows) out.add(Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public String index() {
        List<Map<String, Object>> items = list("active", 100);
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> item : items) {
            lines.add("- " + item.get("id") + ": " + str(item.get("title")) + " — " + str(item.get("summary")));
        }
        return clip(String.join("\n", lines), 8000);
    }

    public List<Map<String, Object>> search(String query, int limit) {
        List<String> terms = new ArrayList<>();
        Matcher m = TERM.matcher(query == null ? "" : query);
        while (m.find()) terms.add(m.group().toLowerCase(Locale.ROOT));
        if (terms.isEmpty()) return List.of();
        List<Map<String, Object>> matches = new ArrayList<>();
        for (Map<String, Object> item : list("active", 500)) {
            String haystack = (str(item.get("title")) + " " + str(item.get("summary")) + " " + str(item.get("content")))
                    .toLowerCase(Locale.ROOT);
            int score = 0;
            for (String term : terms) {
                int from = 0;
                while (true) {
                    int idx = haystack.indexOf(term, from);
                    if (idx < 0) break;
                    score++;
                    from = idx + term.length();
                }
            }
            if (score > 0) matches.add(item);
        }
        matches.sort((a, b) -> {
            int cmp = Integer.compare(score(b, terms), score(a, terms));
            return cmp != 0 ? cmp : String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id")));
        });
        int cap = Math.max(1, Math.min(limit, 100));
        return matches.size() > cap ? new ArrayList<>(matches.subList(0, cap)) : matches;
    }

    private static int score(Map<String, Object> item, List<String> terms) {
        String haystack = (str(item.get("title")) + " " + str(item.get("summary")) + " " + str(item.get("content")))
                .toLowerCase(Locale.ROOT);
        int score = 0;
        for (String term : terms) {
            int from = 0;
            while (true) {
                int idx = haystack.indexOf(term, from);
                if (idx < 0) break;
                score++;
                from = idx + term.length();
            }
        }
        return score;
    }

    public Map<String, Object> approve(String entryId, String reviewer, Map<String, Boolean> checks) {
        MemoryService.validateReview(reviewer, checks);
        Map<String, Object> item = get(entryId);
        if (!"candidate".equals(item.get("status"))) {
            throw new IllegalArgumentException("Only a candidate can be approved");
        }
        if (KnowledgeScan.anyFlag(flags(item.get("risk_flags")))) {
            throw new IllegalArgumentException("Candidate contains a secret or instruction pattern; revise it before approval");
        }
        if (!sourceExists(str(item.get("source_type")), str(item.get("source_ref")))) {
            throw new IllegalArgumentException("Candidate source cannot be verified");
        }
        try {
            db.immediateTransaction(c -> {
                String stamp = Util.now();
                Row currentRow = Database.queryOne(c, "SELECT data_json FROM wiki_entries WHERE id=? AND project_id=?", entryId, projectId);
                Map<String, Object> current = currentRow == null ? null : Json.toMap(Json.loads(currentRow.str("data_json", "{}"), null));
                if (current == null || !"candidate".equals(current.get("status"))) {
                    throw new IllegalArgumentException("Only a candidate can be approved");
                }
                String previousId = current.get("supersedes_id") == null ? null : String.valueOf(current.get("supersedes_id"));
                if (previousId != null && !previousId.isEmpty()) {
                    Row row = Database.queryOne(c, "SELECT data_json FROM wiki_entries WHERE id=? AND project_id=?", previousId, projectId);
                    Map<String, Object> previous = row == null ? null : Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                    if (previous == null || !List.of("active", "quarantined").contains(String.valueOf(previous.get("status")))) {
                        throw new IllegalArgumentException("The replaced entry is no longer current");
                    }
                    previous.put("status", "superseded");
                    previous.put("replaced_by_id", current.get("id"));
                    previous.put("updated_at", stamp);
                    Database.update(c, "UPDATE wiki_entries SET status=?,data_json=?,updated_at=? WHERE id=?",
                            "superseded", Json.dumps(previous), stamp, previousId);
                }
                Map<String, Object> review = new LinkedHashMap<>();
                review.put("reviewer", reviewer.strip());
                review.put("checks", checks);
                review.put("reviewed_at", stamp);
                current.put("status", "active");
                current.put("review", review);
                current.put("updated_at", stamp);
                Database.update(c, "UPDATE wiki_entries SET status=?,data_json=?,updated_at=? WHERE id=?",
                        "active", Json.dumps(current), stamp, entryId);
                item.clear();
                item.putAll(current);
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return item;
    }

    public Map<String, Object> quarantine(String entryId, String reason) {
        if (reason == null || reason.strip().isEmpty()) throw new IllegalArgumentException("A quarantine reason is required");
        Map<String, Object> item = get(entryId);
        if (!List.of("candidate", "active").contains(String.valueOf(item.get("status")))) {
            throw new IllegalArgumentException("Only a candidate or active entry can be quarantined");
        }
        item.put("status", "quarantined");
        item.put("quarantine_reason", reason.strip());
        item.put("updated_at", Util.now());
        try {
            db.execute("UPDATE wiki_entries SET status=?,data_json=?,updated_at=? WHERE id=?",
                    "quarantined", Json.dumps(item), item.get("updated_at"), entryId);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return item;
    }

    public List<Map<String, Object>> history(String entryId) {
        Map<String, Object> item = get(entryId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> entry : list(null, 500)) {
            if (String.valueOf(entry.get("lineage_id")).equals(String.valueOf(item.get("lineage_id")))) out.add(entry);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> flags(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Boolean> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), Boolean.TRUE.equals(e.getValue()));
            return out;
        }
        return new LinkedHashMap<>();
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
