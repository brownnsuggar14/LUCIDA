package com.twellium;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Safe copies of the live database into a folder (for example a Google Drive for desktop folder).
 * Settings in data/backup.properties: folder, keep (copies to keep, default 30), time (HH:mm each day, default 02:00).
 * Only the database is copied: smtp.properties (mail password) is never copied.
 */
final class Backup {
    record Info(String name, long size, String modified) {}
    private static final Pattern NAME = Pattern.compile("twellium-\\d{8}-\\d{6}(-\\d+)?\\.db");

    private final Db db; private final Audit audit; private final Path file;
    private volatile String folder = ""; private volatile int keep = 30; private volatile LocalTime time = LocalTime.of(2, 0);
    private volatile String last = "No backup has run yet."; private volatile boolean lastOk = true;
    private final ScheduledExecutorService sched = Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "backup"); t.setDaemon(true); return t; });

    Backup(Db db, Audit audit, Path dataDir) {
        this.db = db; this.audit = audit; this.file = dataDir.resolve("backup.properties");
        Properties p = new Properties();
        if (Files.exists(file)) try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); } catch (IOException e) { last = "Could not read backup.properties."; lastOk = false; }
        folder = p.getProperty("folder", "").trim();
        try { keep = Math.max(1, Math.min(1000, Integer.parseInt(p.getProperty("keep", "30").trim()))); } catch (NumberFormatException e) { keep = 30; }
        try { time = LocalTime.parse(p.getProperty("time", "02:00").trim()); } catch (Exception e) { time = LocalTime.of(2, 0); }
        String prev = db.meta("last_backup"); if (prev != null) last = prev;
        if (configured()) scheduleNext();
    }

    boolean configured() { return !folder.isEmpty(); }
    String folder() { return folder; }
    int keep() { return keep; }
    String time() { return time.toString(); }
    String status() { return last; }
    boolean lastOk() { return lastOk; }

    private void scheduleNext() {
        LocalDateTime now = LocalDateTime.now(), next = now.toLocalDate().atTime(time);
        if (!next.isAfter(now)) next = next.plusDays(1);
        long delay = Duration.between(now, next).toMillis();
        sched.schedule(() -> { try { run("system"); } finally { scheduleNext(); } }, delay, TimeUnit.MILLISECONDS);
    }

    /** Writes one verified copy and removes the oldest beyond 'keep'. Returns null on success, otherwise the problem. */
    synchronized String run(String by) {
        if (!configured()) return "No backup folder is set. Create data/backup.properties (see backup.properties.example).";
        try {
            Path dir = Path.of(folder); Files.createDirectories(dir);
            String base = "twellium-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")); Path target = dir.resolve(base + ".db"); int n = 1;
            while (Files.exists(target)) target = dir.resolve(base + "-" + (n++) + ".db");
            db.copyTo(target);
            long jobs;
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + target.toAbsolutePath()); Statement s = c.createStatement()) {
                try (ResultSet r = s.executeQuery("PRAGMA integrity_check")) { r.next(); if (!"ok".equals(r.getString(1))) throw new IOException("the copy failed its integrity check"); }
                try (ResultSet r = s.executeQuery("SELECT count(*) FROM jobs")) { r.next(); jobs = r.getLong(1); }
            }
            long size = Files.size(target);
            List<Path> mine = new ArrayList<>();
            try (var st = Files.list(dir)) { st.filter(p -> NAME.matcher(p.getFileName().toString()).matches()).sorted().forEach(mine::add); }
            while (mine.size() > keep) Files.deleteIfExists(mine.remove(0));
            last = "OK: " + target.getFileName() + " (" + (size / 1024) + " KB, " + jobs + " jobs) at " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm")); lastOk = true;
            db.setMeta("last_backup", last);
            audit.log(by, "-", "BACKUP_OK", target.getFileName().toString(), jobs + " jobs, " + (size / 1024) + " KB, keeping " + keep);
            return null;
        } catch (Exception e) {
            last = "FAILED at " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm")) + ": " + e.getMessage(); lastOk = false;
            audit.log(by, "-", "BACKUP_FAILED", folder, String.valueOf(e.getMessage()));
            return String.valueOf(e.getMessage());
        }
    }

    List<Info> files() {
        List<Info> out = new ArrayList<>();
        if (!configured() || !Files.isDirectory(Path.of(folder))) return out;
        try (var st = Files.list(Path.of(folder))) {
            st.filter(p -> NAME.matcher(p.getFileName().toString()).matches()).sorted(Comparator.reverseOrder()).limit(60).forEach(p -> {
                try { out.add(new Info(p.getFileName().toString(), Files.size(p), Instant.ofEpochMilli(Files.getLastModifiedTime(p).toMillis()).toString())); } catch (IOException ignored) { }
            });
        } catch (IOException ignored) { }
        return out;
    }

    /** A temporary copy for the browser download button. The caller deletes it. */
    Path temporaryCopy() throws IOException {
        Path t = Files.createTempFile("twellium-download-", ".db"); Files.delete(t);   // VACUUM INTO needs a path that does not exist
        db.copyTo(t); return t;
    }
}
