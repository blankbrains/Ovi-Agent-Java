package com.oviagent.host.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 与 Python {@code ovi_agent.memory_search} 对齐：FTS5 trigram + 可选向量召回 + RRF 融合。 */
public class MemorySearch {

    /** 可选向量嵌入适配器；与聊天模型设置相互独立。 */
    public interface EmbeddingAdapter {
        String modelName();
        List<List<Double>> embedDocuments(List<String> texts);
        List<Double> embedQuery(String text);
    }

    /** OpenAI 兼容的独立 embedding 端点。 */
    public static class OpenAIEmbeddingAdapter implements EmbeddingAdapter {
        private final String baseUrl;
        private final String apiKey;
        private final String model;
        private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        public OpenAIEmbeddingAdapter(String baseUrl, String apiKey, String model) {
            this.baseUrl = baseUrl.replaceAll("/+$", "");
            this.apiKey = apiKey;
            this.model = model;
        }

        @Override
        public String modelName() {
            return model;
        }

        private List<List<Double>> embed(List<String> texts) {
            try {
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("model", model);
                body.put("input", texts);
                HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/embeddings"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(Json.dumps(body), StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 300) throw new IllegalStateException("embedding HTTP " + response.statusCode());
                JsonNode data = Json.MAPPER.readTree(response.body()).path("data");
                List<JsonNode> items = new ArrayList<>();
                data.forEach(items::add);
                items.sort(Comparator.comparingInt(n -> n.path("index").asInt(0)));
                if (items.size() != texts.size()) throw new IllegalArgumentException("Embedding response length mismatch");
                List<List<Double>> out = new ArrayList<>();
                for (JsonNode item : items) {
                    List<Double> vector = new ArrayList<>();
                    item.path("embedding").forEach(v -> vector.add(v.asDouble()));
                    out.add(vector);
                }
                return out;
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("embedding request failed: " + e.getMessage(), e);
            }
        }

        @Override
        public List<List<Double>> embedDocuments(List<String> texts) {
            List<List<Double>> result = new ArrayList<>();
            for (int start = 0; start < texts.size(); start += 16) {
                result.addAll(embed(texts.subList(start, Math.min(start + 16, texts.size()))));
            }
            return result;
        }

        @Override
        public List<Double> embedQuery(String text) {
            return embed(List.of(text)).get(0);
        }
    }

    private static final Pattern WORD = Pattern.compile("[\\w\\u4e00-\\u9fff]+");

    private final Database db;
    private final EmbeddingAdapter embedding;

    public MemorySearch(Database db, EmbeddingAdapter embedding) {
        this.db = db;
        this.embedding = embedding;
    }

    /** The FTS table is disposable; rebuild it from reviewed active records. */
    public void rebuild() {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active'");
            db.transaction(c -> {
                Database.update(c, "DELETE FROM memories_fts");
                for (Row row : rows) {
                    Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                    if (memory.get("review") instanceof Map<?, ?> review && !review.isEmpty()) {
                        Database.update(c, "INSERT INTO memories_fts(id,title,summary,content) VALUES(?,?,?,?)",
                                memory.get("id"), str(memory.get("title")), str(memory.get("summary")), str(memory.get("content")));
                    }
                }
                Database.update(c, "DELETE FROM memory_vectors WHERE id NOT IN (SELECT id FROM memories WHERE status='active')");
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public void sync(Map<String, Object> memory) {
        try {
            db.transaction(c -> {
                Database.update(c, "DELETE FROM memories_fts WHERE id=?", memory.get("id"));
                boolean reviewed = memory.get("review") instanceof Map<?, ?> r && !r.isEmpty();
                if ("active".equals(memory.get("status")) && reviewed) {
                    Database.update(c, "INSERT INTO memories_fts(id,title,summary,content) VALUES(?,?,?,?)",
                            memory.get("id"), str(memory.get("title")), str(memory.get("summary")), str(memory.get("content")));
                } else {
                    Database.update(c, "DELETE FROM memory_vectors WHERE id=?", memory.get("id"));
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> recall(String query, int limit) {
        String q = query == null ? "" : query.strip();
        if (q.length() > 1600) q = q.substring(0, 1600);
        if (q.isEmpty()) return List.of();
        // Quoted terms prevent FTS syntax in user text from becoming a MATCH expression.
        List<String> allTerms = new ArrayList<>();
        Matcher m = WORD.matcher(q.toLowerCase(Locale.ROOT));
        while (m.find() && allTerms.size() < 32) allTerms.add(m.group());
        List<String> terms = new ArrayList<>();
        List<String> shortTerms = new ArrayList<>();
        for (String t : allTerms) {
            if (t.length() >= 3 && terms.size() < 24) terms.add(t);
            else if (t.length() == 2 && shortTerms.size() < 8) shortTerms.add(t);
        }
        List<String> ftsIds = new ArrayList<>();
        if (!terms.isEmpty()) {
            List<String> quoted = new ArrayList<>();
            for (String t : terms) quoted.add("\"" + t.replace("\"", "\"\"") + "\"");
            String match = String.join(" OR ", quoted);
            try {
                List<Row> rows = db.fetchAll(
                        "SELECT id FROM memories_fts WHERE memories_fts MATCH ? ORDER BY bm25(memories_fts) LIMIT 30", match);
                for (Row row : rows) ftsIds.add(row.str("id"));
            } catch (Exception e) {
                // Old SQLite builds may lack trigram FTS; vector search can still work.
            }
        }
        for (String term : shortTerms) {
            String escaped = term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            try {
                String like = "%" + escaped + "%";
                List<Row> rows = db.fetchAll(
                        "SELECT id FROM memories_fts WHERE title LIKE ? ESCAPE '\\' OR summary LIKE ? ESCAPE '\\' "
                                + "OR content LIKE ? ESCAPE '\\' LIMIT 30", like, like, like);
                for (Row row : rows) {
                    String id = row.str("id");
                    if (!ftsIds.contains(id)) ftsIds.add(id);
                }
            } catch (Exception e) {
                // ignore
            }
        }
        List<String> vectorIds = new ArrayList<>();
        if (embedding != null) {
            try {
                ensureVectors();
                List<Double> queryVector = embedding.embedQuery(q);
                List<Row> rows = db.fetchAll("SELECT id,vector_json FROM memory_vectors WHERE model=?", embedding.modelName());
                List<Map.Entry<String, Double>> ranked = new ArrayList<>();
                for (Row row : rows) {
                    JsonNode node = Json.loads(row.str("vector_json", "[]"), null);
                    List<Double> vec = new ArrayList<>();
                    if (node != null && node.isArray()) node.forEach(v -> vec.add(v.asDouble()));
                    ranked.add(new java.util.AbstractMap.SimpleEntry<>(row.str("id"), cosine(queryVector, vec)));
                }
                ranked.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
                for (Map.Entry<String, Double> e : ranked) {
                    if (vectorIds.size() >= 30) break;
                    if (e.getValue() >= 0.25) vectorIds.add(e.getKey());
                }
            } catch (Exception e) {
                // Embedding outages must not interrupt a Run.
            }
        }
        Map<String, Double> scores = new LinkedHashMap<>();
        addRrf(scores, ftsIds, 1.0);
        addRrf(scores, vectorIds, 1.0);
        if (scores.isEmpty()) return List.of();
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active'");
            List<Map<String, Object>> active = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                Object review = item.get("review");
                boolean reviewed = review instanceof Map<?, ?> rm && !rm.isEmpty();
                if (reviewed && scores.containsKey(String.valueOf(item.get("id")))) {
                    active.add(item);
                }
            }
            active.sort((a, b) -> {
                int cmp = Double.compare(scores.get(String.valueOf(b.get("id"))), scores.get(String.valueOf(a.get("id"))));
                return cmp != 0 ? cmp : String.valueOf(a.get("id")).compareTo(String.valueOf(b.get("id")));
            });
            return active.size() > limit ? new ArrayList<>(active.subList(0, limit)) : active;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void addRrf(Map<String, Double> scores, List<String> ids, double weight) {
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            scores.merge(id, weight / (60 + (i + 1)), Double::sum);
        }
    }

    private static double cosine(List<Double> left, List<Double> right) {
        if (left == null || right == null || left.size() != right.size() || left.isEmpty()) return 0.0;
        double dot = 0, nl = 0, nr = 0;
        for (int i = 0; i < left.size(); i++) {
            double a = left.get(i), b = right.get(i);
            dot += a * b;
            nl += a * a;
            nr += b * b;
        }
        if (nl == 0 || nr == 0) return 0.0;
        return dot / (Math.sqrt(nl) * Math.sqrt(nr));
    }

    private void ensureVectors() {
        if (embedding == null) return;
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories WHERE status='active'");
            Map<String, Row> stored = new LinkedHashMap<>();
            for (Row row : db.fetchAll("SELECT id,model,content_hash FROM memory_vectors")) {
                stored.put(row.str("id"), row);
            }
            List<String[]> pending = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                Object review = memory.get("review");
                if (!(review instanceof Map<?, ?> rm && !rm.isEmpty())) continue;
                String content = (str(memory.get("title")) + "\n" + str(memory.get("summary")) + "\n" + str(memory.get("content")));
                if (content.length() > 12000) content = content.substring(0, 12000);
                String digest = RuntimePolicy.sha256Hex(content.getBytes(StandardCharsets.UTF_8));
                Row indexed = stored.get(String.valueOf(memory.get("id")));
                if (indexed == null || !embedding.modelName().equals(indexed.str("model"))
                        || !digest.equals(indexed.str("content_hash"))) {
                    pending.add(new String[]{String.valueOf(memory.get("id")), content, digest});
                }
            }
            for (int start = 0; start < pending.size(); start += 16) {
                List<String[]> batch = pending.subList(start, Math.min(start + 16, pending.size()));
                List<String> texts = new ArrayList<>();
                for (String[] item : batch) texts.add(item[1]);
                List<List<Double>> vectors = embedding.embedDocuments(texts);
                if (vectors.size() != batch.size()) throw new IllegalArgumentException("Embedding response length mismatch");
                db.transaction(c -> {
                    for (int i = 0; i < batch.size(); i++) {
                        Database.update(c, "INSERT INTO memory_vectors(id,model,content_hash,vector_json) VALUES(?,?,?,?) "
                                        + "ON CONFLICT(id) DO UPDATE SET model=excluded.model,content_hash=excluded.content_hash,vector_json=excluded.vector_json",
                                batch.get(i)[0], embedding.modelName(), batch.get(i)[2], Json.dumps(vectors.get(i)));
                    }
                    return null;
                });
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }
}
