package com.twellium;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;

/** Append-only audit trail in the database. Each row carries a hash of the previous row, so edits or removals can be detected. */
final class Audit {
    record Entry(long id, String time, String user, String ip, String action, String target, String details, String prev, String hash) {}

    private static final String ZERO = "0".repeat(64);
    private final Db db;
    private long nextId = 1;
    private String lastHash = ZERO;

    Audit(Db db) {
        this.db = db;
        db.one("SELECT id, hash FROM audit ORDER BY id DESC LIMIT 1", r -> new Object[]{r.getLong(1), r.getString(2)}).ifPresent(o -> { nextId = (Long) o[0] + 1; lastHash = (String) o[1]; });
    }

    private static String clean(String s, int max) {
        if (s == null) return "";
        s = s.replace('\r', ' ').replace('\n', ' ').trim();
        return s.length() > max ? s.substring(0, max) : s;
    }
    static String sha(String s) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static String compute(String prev, long id, String time, String user, String ip, String action, String target, String details) {
        return sha(prev + "|" + id + "|" + time + "|" + user + "|" + ip + "|" + action + "|" + target + "|" + details);
    }

    synchronized void log(String user, String ip, String action, String target, String details) {
        String t = Instant.now().toString(), u = clean(user, 40), i = clean(ip, 45), a = clean(action, 40), tg = clean(target, 80), d = clean(details, 500);
        String h = compute(lastHash, nextId, t, u, i, a, tg, d);
        try {
            db.update("INSERT INTO audit(id,time,user,ip,action,target,details,prev,hash) VALUES(?,?,?,?,?,?,?,?,?)", nextId, t, u, i, a, tg, d, lastHash, h);
            nextId++; lastHash = h;
        } catch (RuntimeException e) { System.err.println("Audit write failed: " + e.getMessage()); }
    }

    private static Entry row(java.sql.ResultSet r) throws java.sql.SQLException {
        return new Entry(r.getLong("id"), r.getString("time"), r.getString("user"), r.getString("ip"), r.getString("action"), r.getString("target"), r.getString("details"), r.getString("prev"), r.getString("hash"));
    }
    synchronized List<Entry> all() { return db.query("SELECT * FROM audit ORDER BY id", Audit::row); }
    synchronized List<Entry> forTarget(String target) { return db.query("SELECT * FROM audit WHERE target = ? ORDER BY id DESC LIMIT 15", Audit::row, target); }

    /** Returns null when the chain is intact, otherwise a description of the first problem. */
    synchronized String verify() {
        try {
            String prev = ZERO; long expect = 1;
            for (Entry e : all()) {
                if (e.id() != expect) return "Entry " + expect + " is missing or out of order (found " + e.id() + ").";
                if (!e.prev().equals(prev)) return "Entry " + e.id() + " does not follow the previous entry.";
                if (!compute(prev, e.id(), e.time(), e.user(), e.ip(), e.action(), e.target(), e.details()).equals(e.hash())) return "Entry " + e.id() + " has been altered.";
                prev = e.hash(); expect++;
            }
            return null;
        } catch (RuntimeException ex) { return "The audit trail could not be read."; }
    }
}
