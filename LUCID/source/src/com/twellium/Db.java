package com.twellium;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.Callable;

/**
 * The one SQLite database (data/twellium.db). A single connection is shared and every call is synchronized,
 * so all requests are serialized safely. WAL mode lets other tools read the file while the app runs.
 */
final class Db {
    static final class DbException extends RuntimeException { DbException(String m, Throwable c) { super(m, c); } }
    interface Row<T> { T map(ResultSet rs) throws SQLException; }

    final Path file;
    private final Connection c;

    Db(Path dir) throws IOException {
        Files.createDirectories(dir);
        file = dir.resolve("twellium.db");
        try {
            c = DriverManager.getConnection("jdbc:sqlite:" + file.toAbsolutePath());
            try (Statement s = c.createStatement()) {
                s.execute("PRAGMA journal_mode=WAL"); s.execute("PRAGMA foreign_keys=ON"); s.execute("PRAGMA busy_timeout=5000"); s.execute("PRAGMA synchronous=NORMAL");
            }
            migrateSchema();
        } catch (SQLException e) { throw new IOException("Could not open the database " + file + ": " + e.getMessage(), e); }
    }

    // ---------- schema (add a new step at the end of STEPS to change the structure later) ----------
    private static final String[][] STEPS = {
        { // version 1
            "CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)",
            "CREATE TABLE jobs(ref TEXT PRIMARY KEY COLLATE NOCASE, type TEXT NOT NULL, order_no TEXT NOT NULL DEFAULT '', bl TEXT NOT NULL DEFAULT '', goods TEXT NOT NULL DEFAULT '', containers INTEGER NOT NULL DEFAULT 0, size TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'Open', invoice_no TEXT NOT NULL DEFAULT '', invoice_date TEXT NOT NULL DEFAULT '', on_statement INTEGER NOT NULL DEFAULT 0, advance TEXT NOT NULL DEFAULT '0.00', source TEXT NOT NULL DEFAULT '', notes TEXT NOT NULL DEFAULT '', version INTEGER NOT NULL DEFAULT 1, updated_by TEXT NOT NULL DEFAULT '', updated_at TEXT NOT NULL DEFAULT '')",
            "CREATE TABLE charges(id INTEGER PRIMARY KEY AUTOINCREMENT, job_ref TEXT NOT NULL REFERENCES jobs(ref) ON UPDATE CASCADE ON DELETE CASCADE, type TEXT NOT NULL, amount TEXT NOT NULL, taxable INTEGER NOT NULL DEFAULT 0, source TEXT NOT NULL DEFAULT '', status TEXT NOT NULL DEFAULT 'Paid', version INTEGER NOT NULL DEFAULT 1)",
            "CREATE INDEX charges_job ON charges(job_ref)",
            "CREATE TABLE trans(id INTEGER PRIMARY KEY AUTOINCREMENT, date TEXT NOT NULL, type TEXT NOT NULL, ref TEXT NOT NULL DEFAULT '', bl TEXT NOT NULL DEFAULT '', job_ref TEXT NOT NULL DEFAULT '', debit TEXT NOT NULL DEFAULT '0.00', credit TEXT NOT NULL DEFAULT '0.00', source TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX trans_job ON trans(job_ref)",
            "CREATE TABLE types(name TEXT PRIMARY KEY, nature TEXT NOT NULL DEFAULT '', tracked INTEGER NOT NULL DEFAULT 0, sort_order INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE rates(id INTEGER PRIMARY KEY AUTOINCREMENT, band TEXT NOT NULL, size TEXT NOT NULL, item TEXT NOT NULL, rate TEXT NOT NULL, basis TEXT NOT NULL DEFAULT '')",
            "CREATE TABLE users(name TEXT PRIMARY KEY COLLATE NOCASE, salt TEXT NOT NULL, hash TEXT NOT NULL, question INTEGER NOT NULL, a_salt TEXT NOT NULL, a_hash TEXT NOT NULL, role TEXT NOT NULL, must_change INTEGER NOT NULL DEFAULT 0, created TEXT NOT NULL, email TEXT NOT NULL DEFAULT '')",
            "CREATE TABLE resets(hash TEXT PRIMARY KEY, user TEXT NOT NULL, expires INTEGER NOT NULL)",
            "CREATE TABLE audit(id INTEGER PRIMARY KEY, time TEXT NOT NULL, user TEXT NOT NULL, ip TEXT NOT NULL, action TEXT NOT NULL, target TEXT NOT NULL, details TEXT NOT NULL, prev TEXT NOT NULL, hash TEXT NOT NULL)",
            "CREATE INDEX audit_target ON audit(target)"
        }
    };

    private void migrateSchema() throws SQLException {
        int have = 0;
        try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT name FROM sqlite_master WHERE type='table' AND name='meta'")) {
            if (r.next()) try (ResultSet v = c.createStatement().executeQuery("SELECT value FROM meta WHERE key='schema_version'")) { if (v.next()) have = Integer.parseInt(v.getString(1)); }
        }
        for (int v = have; v < STEPS.length; v++) {
            c.setAutoCommit(false);
            try {
                for (String sql : STEPS[v]) try (Statement s = c.createStatement()) { s.execute(sql); }
                try (PreparedStatement p = c.prepareStatement("INSERT INTO meta(key,value) VALUES('schema_version',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")) { p.setString(1, String.valueOf(v + 1)); p.executeUpdate(); }
                c.commit();
            } catch (SQLException e) { c.rollback(); throw e; } finally { c.setAutoCommit(true); }
        }
    }

    // ---------- helpers ----------
    private static void bind(PreparedStatement p, Object[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) {
            Object a = args[i];
            if (a instanceof BigDecimal b) p.setString(i + 1, b.toPlainString());
            else if (a instanceof Boolean b) p.setInt(i + 1, b ? 1 : 0);
            else p.setObject(i + 1, a);
        }
    }
    synchronized <T> List<T> query(String sql, Row<T> m, Object... args) {
        try (PreparedStatement p = c.prepareStatement(sql)) {
            bind(p, args);
            try (ResultSet r = p.executeQuery()) { List<T> out = new ArrayList<>(); while (r.next()) out.add(m.map(r)); return out; }
        } catch (SQLException e) { throw new DbException("Database error: " + e.getMessage(), e); }
    }
    synchronized <T> Optional<T> one(String sql, Row<T> m, Object... args) { List<T> l = query(sql, m, args); return l.isEmpty() ? Optional.empty() : Optional.of(l.get(0)); }
    synchronized int update(String sql, Object... args) {
        try (PreparedStatement p = c.prepareStatement(sql)) { bind(p, args); return p.executeUpdate(); }
        catch (SQLException e) { throw new DbException("Database error: " + e.getMessage(), e); }
    }
    synchronized long insert(String sql, Object... args) {
        update(sql, args);
        return one("SELECT last_insert_rowid()", r -> r.getLong(1)).orElse(0L);
    }
    synchronized long count(String table) { return one("SELECT count(*) FROM " + table, r -> r.getLong(1)).orElse(0L); }
    synchronized String meta(String key) { return one("SELECT value FROM meta WHERE key=?", r -> r.getString(1), key).orElse(null); }
    synchronized void setMeta(String key, String value) { update("INSERT INTO meta(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value", key, value); }

    /** Run several statements as one all-or-nothing transaction. */
    synchronized <T> T tx(Callable<T> work) {
        try {
            c.setAutoCommit(false);
            try { T r = work.call(); c.commit(); return r; }
            catch (Exception e) { c.rollback(); if (e instanceof RuntimeException re) throw re; throw new DbException("Database error: " + e.getMessage(), e); }
            finally { c.setAutoCommit(true); }
        } catch (SQLException e) { throw new DbException("Database error: " + e.getMessage(), e); }
    }

    /** A consistent copy of the live database (safe while people are working). */
    synchronized void copyTo(Path target) {
        String t = target.toAbsolutePath().toString().replace("'", "''");
        try (Statement s = c.createStatement()) { s.execute("VACUUM INTO '" + t + "'"); }
        catch (SQLException e) { throw new DbException("Backup failed: " + e.getMessage(), e); }
    }
}
