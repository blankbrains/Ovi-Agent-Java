package com.oviagent.host.core;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.util.Json;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 与 Python {@code ovi_agent.memory_store} 对齐：Markdown 是持久源，SQLite 是可重建投影。
 * 文件格式与 Python 版保持一致（YAML front matter），可互相读取。
 */
public class MemoryMarkdownStore {

    private final Database db;
    private final Path directory;

    public MemoryMarkdownStore(Database db) {
        this(db, db.path().toAbsolutePath().getParent().resolve("memory"));
    }

    public MemoryMarkdownStore(Database db, Path directory) {
        this.db = db;
        this.directory = directory;
    }

    public Path directory() {
        return directory;
    }

    public Path path(String memoryId) {
        if (memoryId == null || !memoryId.matches("^[0-9a-f]{32}$")) {
            throw new IllegalArgumentException("invalid memory id");
        }
        return directory.resolve(memoryId + ".md");
    }

    public Map<String, Object> read(Path path) {
        try {
            if (Files.isSymbolicLink(path) || Files.size(path) > 512_000) {
                throw new IllegalArgumentException("unsafe memory file");
            }
            String text = Files.readString(path, StandardCharsets.UTF_8);
            if (!text.startsWith("---\n")) throw new IllegalArgumentException("invalid memory front matter");
            int end = text.indexOf("\n---\n", 4);
            if (end < 0) throw new IllegalArgumentException("invalid memory front matter");
            String header = text.substring(4, end);
            String content = text.substring(end + 5);
            Object loaded = yaml().load(header);
            if (!(loaded instanceof Map<?, ?> metadataRaw)) throw new IllegalArgumentException("invalid memory front matter");
            Map<String, Object> metadata = new LinkedHashMap<>();
            for (Map.Entry<?, ?> e : metadataRaw.entrySet()) metadata.put(String.valueOf(e.getKey()), e.getValue());
            String stem = path.getFileName().toString().replaceFirst("\\.md$", "");
            if (!stem.equals(String.valueOf(metadata.get("id")))) {
                throw new IllegalArgumentException("memory metadata id mismatch");
            }
            metadata.put("content", stripTrailingNewlines(content));
            return metadata;
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read memory file: " + e.getMessage());
        }
    }

    public void write(Map<String, Object> memory) {
        Path target = path(String.valueOf(memory.get("id")));
        Map<String, Object> metadata = new TreeMap<>();
        for (Map.Entry<String, Object> e : memory.entrySet()) {
            if (!"content".equals(e.getKey())) metadata.put(e.getKey(), e.getValue());
        }
        String rendered = "---\n" + dumpYaml(metadata) + "---\n" + (memory.get("content") == null ? "" : String.valueOf(memory.get("content"))) + "\n";
        atomicWrite(target, rendered);
    }

    private void atomicWrite(Path target, String rendered) {
        try {
            Files.createDirectories(directory);
            byte[] encoded = rendered.getBytes(StandardCharsets.UTF_8);
            if (encoded.length > 512_000) throw new IllegalArgumentException("memory file too large");
            Path temporary = target.resolveSibling("." + target.getFileName() + "." + ProcessHandle.current().pid() + ".tmp");
            try {
                Files.write(temporary, encoded);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailed) {
                Files.write(temporary, encoded);
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot write memory file: " + e.getMessage());
        }
    }

    public void writeCore(Map<String, Object> entries) {
        Map<String, Object> headerData = new TreeMap<>();
        headerData.put("entries", entries);
        String header = dumpYaml(headerData);
        List<String> keys = new ArrayList<>(entries.keySet());
        keys.sort(Comparator.naturalOrder());
        List<String> lines = new ArrayList<>();
        for (String key : keys) {
            Object value = entries.get(key);
            if (value instanceof Map<?, ?> m) {
                Object v = m.get("value");
                lines.add("- **" + key + "**: " + (v == null ? "" : String.valueOf(v)));
            }
        }
        atomicWrite(directory.resolve("CORE.md"), "---\n" + header + "---\n# Core Memory\n\n" + String.join("\n", lines) + "\n");
    }

    public void reconcileCore() {
        Path target = directory.resolve("CORE.md");
        try {
            if (Files.exists(target)) {
                if (Files.isSymbolicLink(target) || Files.size(target) > 512_000) {
                    throw new IllegalArgumentException("unsafe core memory file");
                }
                String text = Files.readString(target, StandardCharsets.UTF_8);
                if (!text.startsWith("---\n")) throw new IllegalArgumentException("invalid core memory front matter");
                int end = text.indexOf("\n---\n", 4);
                if (end < 0) throw new IllegalArgumentException("invalid core memory front matter");
                Object loaded = yaml().load(text.substring(4, end));
                if (!(loaded instanceof Map<?, ?> metadata) || !(metadata.get("entries") instanceof Map<?, ?> entries)) {
                    throw new IllegalArgumentException("invalid core memory entries");
                }
                Map<String, Object> normalized = new LinkedHashMap<>();
                for (Map.Entry<?, ?> e : entries.entrySet()) normalized.put(String.valueOf(e.getKey()), e.getValue());
                db.setJson("core_memory_entries", normalized);
            } else {
                Object raw = db.getJson("core_memory_entries", new LinkedHashMap<>());
                writeCore(raw instanceof Map<?, ?> m ? toMap(m) : new LinkedHashMap<>());
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("cannot read core memory: " + e.getMessage());
        }
    }

    /** Import existing files; export legacy SQLite rows that lack a file. */
    public void reconcile() {
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        java.util.Set<String> imported = new java.util.HashSet<>();
        List<Path> files = new ArrayList<>();
        try (var stream = Files.list(directory)) {
            stream.filter(p -> p.getFileName().toString().endsWith(".md")).forEach(files::add);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        files.sort(Comparator.comparing(p -> p.getFileName().toString()));
        for (Path path : files) {
            String stem = path.getFileName().toString().replaceFirst("\\.md$", "");
            if (!stem.matches("^[0-9a-f]{32}$")) continue;
            Map<String, Object> memory = read(path);
            imported.add(String.valueOf(memory.get("id")));
            try {
                Row existing = db.fetchOne("SELECT data_json,updated_at FROM memories WHERE id=?", memory.get("id"));
                if (existing != null && String.valueOf(existing.str("updated_at", "")).compareTo(String.valueOf(memory.get("updated_at"))) > 0) {
                    // Recover an interrupted SQLite-then-file write during an approval.
                    write(Json.toMap(Json.loads(existing.str("data_json", "{}"), null)));
                    continue;
                }
                db.execute("INSERT INTO memories(id,data_json,status,updated_at) VALUES(?,?,?,?) "
                                + "ON CONFLICT(id) DO UPDATE SET data_json=excluded.data_json,status=excluded.status,updated_at=excluded.updated_at",
                        memory.get("id"), Json.dumps(memory), memory.get("status"), memory.get("updated_at"));
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM memories");
            for (Row row : rows) {
                Map<String, Object> memory = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (!imported.contains(String.valueOf(memory.get("id")))) {
                    write(memory);
                }
            }
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        reconcileCore();
    }

    private static Yaml yaml() {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        options.setAllowUnicode(true);
        return new Yaml(options);
    }

    private static String dumpYaml(Object data) {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setAllowUnicode(true);
        options.setWidth(Integer.MAX_VALUE);
        String dumped = new Yaml(options).dump(data);
        return dumped.endsWith("\n") ? dumped : dumped + "\n";
    }

    private static Map<String, Object> toMap(Map<?, ?> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) out.put(String.valueOf(e.getKey()), e.getValue());
        return out;
    }

    private static String stripTrailingNewlines(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '\n') end--;
        return text.substring(0, end);
    }
}
