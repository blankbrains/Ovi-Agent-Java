package com.oviagent.host;

import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {

    @Test
    void schemaCreatesAll21TablesAndFts5Trigram(@TempDir Path tmp) throws Exception {
        Path dbPath = tmp.resolve("test.db");
        Database db = new Database(dbPath);
        db.initialize();

        List<Row> tables = db.fetchAll(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE '%_fts%' ORDER BY name");
        assertEquals(21, tables.size(), "should have 21 tables, got " + tables);

        Row version = db.fetchOne("PRAGMA user_version");
        assertEquals(6, version.intVal("user_version", -1));

        // FTS5 trigram：短中文查询也可命中
        try (Connection c = db.open(); Statement st = c.createStatement()) {
            st.execute("INSERT INTO conversations(id,title,created_at,updated_at) VALUES('c1','t','2026-01-01T00:00:00Z','2026-01-01T00:00:00Z')");
            st.execute("INSERT INTO messages(conversation_id,role,content,created_at) VALUES('c1','user','记住项目代号是猎鹰计划','2026-01-01T00:00:00Z')");
        }
        Row hit = db.fetchOne("SELECT rowid FROM messages_fts WHERE messages_fts MATCH '\"猎鹰计\"'");
        assertNotNull(hit, "trigram FTS should match CJK substring");
    }

    @Test
    void upgradeKeepsOldDataAndCreatesBackup(@TempDir Path tmp) throws Exception {
        Path dbPath = tmp.resolve("old.db");
        try (Connection c = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE conversations(id TEXT PRIMARY KEY, title TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)");
            st.execute("INSERT INTO conversations VALUES('old','legacy','2026-01-01','2026-01-01')");
            st.execute("PRAGMA user_version=1");
        }
        assertTrue(Files.isRegularFile(dbPath));
        Database db = new Database(dbPath);
        db.initialize();

        Row row = db.fetchOne("SELECT title FROM conversations WHERE id='old'");
        assertNotNull(row);
        assertEquals("legacy", row.str("title"));
        long backups;
        try (var s = Files.list(tmp)) {
            backups = s.filter(p -> p.getFileName().toString().contains(".backup-v1-")).count();
        }
        assertEquals(1, backups, "one pre-upgrade backup should exist");
    }
}
