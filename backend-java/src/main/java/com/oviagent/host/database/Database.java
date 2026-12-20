package com.oviagent.host.database;

import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 集中封装 SQLite 初始化与短事务访问（对应 Python {@code ovi_agent.database.Database}）。
 *
 * <p>与 Python 版共用同一套 schema（v6，21 张表）；每次操作打开独立连接，
 * 开启 {@code PRAGMA foreign_keys=ON} 与 {@code busy_timeout}，避免业务层持有长连接。</p>
 */
public class Database {

    private static final Logger log = LoggerFactory.getLogger(Database.class);

    public static final int SCHEMA_VERSION = 6;

    /** 与 Python 版 database.py 的 SCHEMA 完全一致（含 FTS5 trigram 虚表与触发器）。 */
    public static final String SCHEMA = """
            PRAGMA journal_mode=WAL;
            PRAGMA foreign_keys=ON;
            -- 会话消息保存原始记录；Run、事件和检查点分别承载执行状态与可追溯信息。
            CREATE TABLE IF NOT EXISTS conversations(
             id TEXT PRIMARY KEY, title TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS messages(
             id INTEGER PRIMARY KEY AUTOINCREMENT, conversation_id TEXT NOT NULL, role TEXT NOT NULL,
             content TEXT, name TEXT, tool_call_id TEXT, tool_calls_json TEXT, reasoning TEXT, created_at TEXT NOT NULL,
             FOREIGN KEY(conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
            );
            CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(
             content, content='messages', content_rowid='id', tokenize='trigram'
            );
            CREATE TRIGGER IF NOT EXISTS messages_fts_insert AFTER INSERT ON messages BEGIN
             INSERT INTO messages_fts(rowid,content) VALUES(new.id,new.content);
            END;
            CREATE TRIGGER IF NOT EXISTS messages_fts_delete AFTER DELETE ON messages BEGIN
             INSERT INTO messages_fts(messages_fts,rowid,content) VALUES('delete',old.id,old.content);
            END;
            CREATE TRIGGER IF NOT EXISTS messages_fts_update AFTER UPDATE OF content ON messages BEGIN
             INSERT INTO messages_fts(messages_fts,rowid,content) VALUES('delete',old.id,old.content);
             INSERT INTO messages_fts(rowid,content) VALUES(new.id,new.content);
            END;
            CREATE TABLE IF NOT EXISTS runs(
             id TEXT PRIMARY KEY, conversation_id TEXT, status TEXT NOT NULL, user_message TEXT NOT NULL,
             created_at TEXT NOT NULL, started_at TEXT, updated_at TEXT NOT NULL, completed_at TEXT,
             error TEXT, stop_reason TEXT, recovered_from_run_id TEXT, source TEXT, source_id TEXT,
             scheduled_for TEXT, triggered_at TEXT, mode TEXT NOT NULL DEFAULT 'normal'
            );
            CREATE TABLE IF NOT EXISTS events(
             id TEXT PRIMARY KEY, run_id TEXT NOT NULL, sequence INTEGER NOT NULL, type TEXT NOT NULL,
             event_time TEXT NOT NULL, data_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS tasks(
             id TEXT PRIMARY KEY, data_json TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS approvals(
             id TEXT PRIMARY KEY, data_json TEXT NOT NULL, status TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS artifacts(
             id TEXT PRIMARY KEY, data_json TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS automations(
             id TEXT PRIMARY KEY, data_json TEXT NOT NULL, status TEXT NOT NULL, next_run_at TEXT, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS automation_occurrences(
             trigger_id TEXT PRIMARY KEY, automation_id TEXT NOT NULL, scheduled_for TEXT NOT NULL,
             run_id TEXT NOT NULL UNIQUE, state TEXT NOT NULL, created_at TEXT NOT NULL,
             UNIQUE(automation_id, scheduled_for)
            );
            CREATE INDEX IF NOT EXISTS idx_automation_occurrences_automation ON automation_occurrences(automation_id, created_at);
            CREATE TABLE IF NOT EXISTS memories(
             id TEXT PRIMARY KEY, data_json TEXT NOT NULL, status TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE VIRTUAL TABLE IF NOT EXISTS memories_fts USING fts5(
             id UNINDEXED, title, summary, content, tokenize='trigram'
            );
            CREATE TABLE IF NOT EXISTS memory_vectors(
             id TEXT PRIMARY KEY, model TEXT NOT NULL, content_hash TEXT NOT NULL, vector_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS checkpoints(
             run_id TEXT PRIMARY KEY, conversation_id TEXT, sequence INTEGER NOT NULL,
             data_json TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS evidence(
             id TEXT PRIMARY KEY, run_id TEXT NOT NULL, kind TEXT NOT NULL,
             data_json TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_evidence_run ON evidence(run_id, created_at);
            CREATE TABLE IF NOT EXISTS permission_rules(
             id TEXT PRIMARY KEY, tool_name TEXT NOT NULL, effect TEXT NOT NULL,
             scope TEXT NOT NULL, scope_id TEXT NOT NULL, matcher_json TEXT NOT NULL,
             description TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS skill_candidates(
             id TEXT PRIMARY KEY, status TEXT NOT NULL, data_json TEXT NOT NULL,
             created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS skill_versions(
             id TEXT PRIMARY KEY, name TEXT NOT NULL, scope TEXT NOT NULL, version INTEGER NOT NULL,
             data_json TEXT NOT NULL, created_at TEXT NOT NULL,
             UNIQUE(name,scope,version)
            );
            CREATE TABLE IF NOT EXISTS skill_experiments(
             id TEXT PRIMARY KEY, name TEXT NOT NULL, status TEXT NOT NULL,
             data_json TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS skill_cases(
             fingerprint TEXT PRIMARY KEY, split TEXT NOT NULL, experiment_id TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS wiki_entries(
             id TEXT PRIMARY KEY, project_id TEXT NOT NULL, status TEXT NOT NULL,
             data_json TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_wiki_project_status ON wiki_entries(project_id,status,updated_at);
            CREATE TABLE IF NOT EXISTS kv(key TEXT PRIMARY KEY, value_json TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS schema_migrations(version INTEGER PRIMARY KEY, applied_at TEXT NOT NULL);
            """;

    private static final DateTimeFormatter BACKUP_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmssSSS'Z'").withZone(ZoneOffset.UTC);

    private final Path path;

    public Database(Path path) {
        this.path = path;
    }

    public Path path() {
        return path;
    }

    public Connection open() throws SQLException {
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA busy_timeout=15000");
            st.execute("PRAGMA foreign_keys=ON");
            st.execute("PRAGMA journal_mode=WAL");
        }
        return connection;
    }

    /** 初始化数据库：必要时备份旧版本、建表、重建 FTS、写 schema_migrations 与 user_version。 */
    public synchronized void initialize() throws SQLException {
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (java.io.IOException e) {
            throw new SQLException("cannot create database directory", e);
        }
        boolean existing = Files.isRegularFile(path) && fileSize(path) > 0;
        int version = readUserVersion();
        if (version > SCHEMA_VERSION) {
            throw new IllegalStateException("Database schema version " + version + " is newer than this app");
        }
        if (existing && version < SCHEMA_VERSION) {
            // 升级前快照，避免 schema 变更或 FTS 重建影响既有数据。
            String stamp = BACKUP_STAMP.format(Instant.now());
            String stem = path.getFileName().toString().replaceFirst("\\.db$", "");
            Path backup = path.resolveSibling(stem + ".backup-v" + version + "-" + stamp + ".db");
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
                 Statement backupSt = c.createStatement()) {
                // SQLite 的 VACUUM INTO 做一致性快照（WAL 下同样安全）；需在无挂起语句的连接上执行。
                backupSt.execute("VACUUM INTO '" + backup.toAbsolutePath().toString().replace("'", "''") + "'");
            }
            log.info("Database backup created: {}", backup);
        }
        try (Connection c = open(); Statement st = c.createStatement()) {
            for (String sql : splitStatements(SCHEMA)) {
                st.execute(sql);
            }
            if (version < 2) {
                st.execute("INSERT INTO messages_fts(messages_fts) VALUES('rebuild')");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT OR IGNORE INTO schema_migrations(version,applied_at) VALUES(?,?)")) {
                ps.setInt(1, SCHEMA_VERSION);
                ps.setString(2, Util.now());
                ps.executeUpdate();
            }
            st.execute("PRAGMA user_version=" + SCHEMA_VERSION);
        }
    }

    private int readUserVersion() throws SQLException {
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static long fileSize(Path p) {
        try {
            return Files.size(p);
        } catch (java.io.IOException e) {
            return 0;
        }
    }

    /** 按分号切分 SQL 脚本，同时保留 CREATE TRIGGER ... BEGIN ... END 块的完整性。 */
    static List<String> splitStatements(String script) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inTrigger = false;
        String[] lines = script.split("\n");
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("--")) {
                continue;
            }
            String upper = trimmed.toUpperCase();
            if (upper.startsWith("CREATE TRIGGER")) {
                inTrigger = true;
            }
            current.append(line).append('\n');
            if (inTrigger) {
                if (upper.endsWith("END;")) {
                    inTrigger = false;
                    addStatement(out, current);
                }
            } else if (trimmed.endsWith(";")) {
                addStatement(out, current);
            }
        }
        if (!current.toString().trim().isEmpty()) {
            addStatement(out, current);
        }
        return out;
    }

    private static void addStatement(List<String> out, StringBuilder current) {
        String sql = current.toString().trim();
        if (sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1);
        }
        if (!sql.isEmpty()) {
            out.add(sql);
        }
        current.setLength(0);
    }

    public Row fetchOne(String sql, Object... args) throws SQLException {
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? mapRow(rs) : null;
            }
        }
    }

    public List<Row> fetchAll(String sql, Object... args) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapRow(rs));
                }
            }
        }
        return rows;
    }

    public int execute(String sql, Object... args) throws SQLException {
        try (Connection c = open(); PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            return ps.executeUpdate();
        }
    }

    /** 在单个事务中执行回调；回调抛出异常时回滚。使用 BEGIN IMMEDIATE 以按 busy_timeout 等待写锁。 */
    public <T> T transaction(TxWork<T> work) throws SQLException {
        return transaction("BEGIN IMMEDIATE", work);
    }

    /** BEGIN IMMEDIATE 事务：用于自动化 occurrence 认领等需要先写锁的幂等场景。 */
    public <T> T immediateTransaction(TxWork<T> work) throws SQLException {
        return transaction("BEGIN IMMEDIATE", work);
    }

    private <T> T transaction(String begin, TxWork<T> work) throws SQLException {
        // 保持 autoCommit=true，用显式 BEGIN/COMMIT/ROLLBACK 控制事务边界：
        // sqlite-jdbc 的 setAutoCommit(false) 会隐式开启事务，导致 BEGIN IMMEDIATE 报错。
        try (Connection c = open()) {
            try (Statement st = c.createStatement()) {
                st.execute(begin);
            }
            boolean committed = false;
            try {
                T result = work.apply(c);
                try (Statement st = c.createStatement()) {
                    st.execute("COMMIT");
                }
                committed = true;
                return result;
            } finally {
                if (!committed) {
                    try (Statement st = c.createStatement()) {
                        st.execute("ROLLBACK");
                    } catch (SQLException ignored) {
                    }
                }
            }
        }
    }

    @FunctionalInterface
    public interface TxWork<T> {
        T apply(Connection connection) throws SQLException;
    }

    public static void bind(PreparedStatement ps, Object... args) throws SQLException {
        if (args == null) return;
        for (int i = 0; i < args.length; i++) {
            Object v = args[i];
            if (v == null) {
                ps.setObject(i + 1, null);
            } else if (v instanceof Boolean b) {
                ps.setInt(i + 1, b ? 1 : 0);
            } else if (v instanceof Number || v instanceof String || v instanceof byte[]) {
                ps.setObject(i + 1, v);
            } else {
                ps.setObject(i + 1, Json.dumps(v));
            }
        }
    }

    public static Row mapRow(ResultSet rs) throws SQLException {
        ResultSetMetaData md = rs.getMetaData();
        Row row = new Row();
        for (int i = 1; i <= md.getColumnCount(); i++) {
            row.put(md.getColumnLabel(i), rs.getObject(i));
        }
        return row;
    }

    public static List<Row> query(Connection c, String sql, Object... args) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapRow(rs));
                }
            }
        }
        return rows;
    }

    public static Row queryOne(Connection c, String sql, Object... args) throws SQLException {
        List<Row> rows = query(c, sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static int update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, args);
            return ps.executeUpdate();
        }
    }

    public void setJson(String key, Object value) {
        try {
            execute("INSERT INTO kv(key,value_json) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value_json=excluded.value_json",
                    key, Json.dumps(value));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Object getJson(String key, Object defaultValue) {
        Row row;
        try {
            row = fetchOne("SELECT value_json FROM kv WHERE key=?", key);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        if (row == null) return defaultValue;
        return Json.MAPPER.convertValue(Json.loads(row.str("value_json"), null), Object.class);
    }

    public Map<String, Object> getJsonMap(String key, Map<String, Object> defaultValue) {
        Object v = getJson(key, null);
        return v instanceof Map<?, ?> m ? Json.toMap(m) : defaultValue;
    }
}
