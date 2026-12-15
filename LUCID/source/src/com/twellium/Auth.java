package com.twellium;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Users, password hashing (PBKDF2), sessions and brute-force lockouts. */
final class Auth {
    record User(String name, String salt, String hash, int question, String aSalt, String aHash, String role, boolean mustChange, String created, String email) {
        boolean admin() { return "admin".equals(role); }
    }

    static final class Session {
        final String user, csrf; final long created; volatile long last;
        Session(String user, String csrf) { this.user = user; this.csrf = csrf; this.created = this.last = System.currentTimeMillis(); }
    }

    private static final class Lock { int fails; long until; }

    static final String[] QUESTIONS = {
        "What was the name of your first school?", "What is your mother's maiden name?", "What was the name of your first pet?",
        "In which town were you born?", "What was the make of your first car?", "What is the name of your favourite teacher?"
    };
    private static final int ITER = 120_000;
    static final long IDLE_MS = Long.getLong("twellium.idleMs", 30L * 60_000), MAX_MS = 8L * 3600_000;   // -Dtwellium.idleMs=3000 is for tests

    private final Db db;
    private final Map<String, User> users = new LinkedHashMap<>();
    private final SecureRandom rnd = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final Map<String, Lock> locks = new ConcurrentHashMap<>();

    Auth(Db db) {
        this.db = db;
        for (User u : db.query("SELECT * FROM users ORDER BY created, name", r -> new User(r.getString("name"), r.getString("salt"), r.getString("hash"), r.getInt("question"), r.getString("a_salt"),
                r.getString("a_hash"), r.getString("role"), r.getInt("must_change") == 1, r.getString("created"), r.getString("email")))) users.put(u.name().toLowerCase(), u);
        for (String[] v : db.query("SELECT hash, user, expires FROM resets", r -> new String[]{r.getString(1), r.getString(2), String.valueOf(r.getLong(3))})) resets.put(v[0], new String[]{v[1], v[2]});
    }

    // ---------- hashing ----------
    String token(int bytes) { byte[] b = new byte[bytes]; rnd.nextBytes(b); return HexFormat.of().formatHex(b); }
    private String newSalt() { return token(16); }
    private static String hash(String secret, String saltHex) {
        try {
            PBEKeySpec spec = new PBEKeySpec(secret.toCharArray(), HexFormat.of().parseHex(saltHex), ITER, 256);
            return HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (Exception e) { throw new IllegalStateException(e); }
    }
    private static boolean same(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
    static String norm(String answer) { return answer == null ? "" : answer.trim().toLowerCase().replaceAll("\\s+", " "); }

    // ---------- validation ----------
    static String checkUsername(String u) {
        if (u == null || !u.matches("[A-Za-z0-9._-]{3,30}")) return "Username must be 3-30 characters: letters, numbers, dot, dash or underscore.";
        return null;
    }
    static String checkPassword(String pw, String username) {
        if (pw == null || pw.length() < 8) return "Password must be at least 8 characters.";
        if (pw.length() > 100) return "Password is too long.";
        if (!pw.matches(".*[A-Za-z].*") || !pw.matches(".*\\d.*")) return "Password must contain at least one letter and one number.";
        if (username != null && pw.equalsIgnoreCase(username)) return "Password must not be the same as the username.";
        return null;
    }

    // ---------- users ----------
    private void save() {
        db.tx(() -> {
            db.update("DELETE FROM users");
            for (User u : users.values())
                db.update("INSERT INTO users(name,salt,hash,question,a_salt,a_hash,role,must_change,created,email) VALUES(?,?,?,?,?,?,?,?,?,?)", u.name(), u.salt(), u.hash(), u.question(), u.aSalt(), u.aHash(), u.role(), u.mustChange(), u.created(), u.email());
            return null;
        });
    }
    synchronized boolean hasUsers() { return !users.isEmpty(); }
    synchronized Optional<User> find(String name) { return name == null ? Optional.empty() : Optional.ofNullable(users.get(name.toLowerCase())); }
    synchronized List<User> list() { return new ArrayList<>(users.values()); }

    /** Returns an error message, or null when the account was created. The first account becomes the administrator. */
    synchronized String register(String name, String email, String password, int question, String answer) {
        String err = checkUsername(name);
        if (err == null) err = checkPassword(password, name);
        if (err != null) return err;
        if (question < 0 || question >= QUESTIONS.length) return "Choose a security question.";
        if (norm(answer).length() < 2) return "Security answer is too short.";
        if (users.containsKey(name.toLowerCase())) return "That username is already taken.";
        email = email == null ? "" : email.trim();
        String ee = checkEmail(email);
        if (ee != null) return ee;
        final String em0 = email;
        if (!em0.isEmpty() && users.values().stream().anyMatch(x -> x.email().equalsIgnoreCase(em0))) return "That e-mail address is already used by another account.";
        String s = newSalt(), as = newSalt();
        users.put(name.toLowerCase(), new User(name, s, hash(password, s), question, as, hash(norm(answer), as),
                users.isEmpty() ? "admin" : "user", false, LocalDate.now().toString(), email));
        save();
        return null;
    }
    boolean verify(String name, String password) {
        Optional<User> u = find(name);
        if (u.isEmpty()) { hash(password == null ? "" : password, "00112233445566778899aabbccddeeff"); return false; }   // keep timing similar
        return same(hash(password == null ? "" : password, u.get().salt()), u.get().hash());
    }
    boolean verifyAnswer(User u, String answer) { return same(hash(norm(answer), u.aSalt()), u.aHash()); }
    int questionFor(String name) {
        Optional<User> u = find(name);
        return u.map(User::question).orElseGet(() -> Math.floorMod((name == null ? "" : name.toLowerCase()).hashCode(), QUESTIONS.length));
    }
    synchronized void setPassword(String name, String newPassword, boolean mustChange) {
        User u = users.get(name.toLowerCase()); if (u == null) return;
        String s = newSalt();
        users.put(name.toLowerCase(), new User(u.name(), s, hash(newPassword, s), u.question(), u.aSalt(), u.aHash(), u.role(), mustChange, u.created(), u.email()));
        save();
        sessions.values().removeIf(x -> x.user.equalsIgnoreCase(name));   // sign out everywhere
    }
    synchronized void setQuestion(String name, int q, String answer) {
        User u = users.get(name.toLowerCase()); if (u == null) return;
        String as = newSalt();
        users.put(name.toLowerCase(), new User(u.name(), u.salt(), u.hash(), q, as, hash(norm(answer), as), u.role(), u.mustChange(), u.created(), u.email()));
        save();
    }
    /** Administrator reset: returns a one-time temporary password the user must change at next sign-in. */
    synchronized String adminReset(String name) {
        if (!users.containsKey(name.toLowerCase())) return null;
        String temp = token(5) + "Aa" + (10 + rnd.nextInt(90));
        setPassword(name, temp, true);
        return temp;
    }
    synchronized String delete(String name, String actingUser) {
        User u = users.get(name.toLowerCase());
        if (u == null) return "No such user.";
        if (u.name().equalsIgnoreCase(actingUser)) return "You cannot delete your own account.";
        if (u.admin() && users.values().stream().filter(User::admin).count() <= 1) return "You cannot delete the last administrator.";
        users.remove(name.toLowerCase()); save();
        sessions.values().removeIf(x -> x.user.equalsIgnoreCase(name));
        return null;
    }
    synchronized void setRole(String name, String role) {
        User u = users.get(name.toLowerCase()); if (u == null) return;
        users.put(name.toLowerCase(), new User(u.name(), u.salt(), u.hash(), u.question(), u.aSalt(), u.aHash(), role, u.mustChange(), u.created(), u.email()));
        save();
    }


    // ---------- e-mail addresses ----------
    static String checkEmail(String e) {
        if (e == null || e.isEmpty()) return null;                      // optional
        if (e.length() > 120 || !e.matches("[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")) return "Enter a valid e-mail address, or leave it blank.";
        return null;
    }
    synchronized Optional<User> findByEmail(String email) {
        if (email == null || email.isBlank()) return Optional.empty();
        return users.values().stream().filter(u -> u.email().equalsIgnoreCase(email.trim())).findFirst();
    }
    /** Returns an error message, or null when saved. */
    synchronized String setEmail(String name, String email) {
        User u = users.get(name.toLowerCase()); if (u == null) return "No such user.";
        email = email == null ? "" : email.trim();
        String e = checkEmail(email); if (e != null) return e;
        final String em = email;
        if (!em.isEmpty() && users.values().stream().anyMatch(x -> !x.name().equalsIgnoreCase(name) && x.email().equalsIgnoreCase(em))) return "That e-mail address is already used by another account.";
        users.put(name.toLowerCase(), new User(u.name(), u.salt(), u.hash(), u.question(), u.aSalt(), u.aHash(), u.role(), u.mustChange(), u.created(), em));
        save();
        return null;
    }

    // ---------- password reset links ----------
    static final long RESET_MS = 30L * 60_000;
    private final Map<String, String[]> resets = new LinkedHashMap<>();     // token hash -> {user, expiresMillis}
    private final Map<String, ArrayDeque<Long>> sendTimes = new ConcurrentHashMap<>();
    private void saveResets() {
        long now = System.currentTimeMillis();
        resets.entrySet().removeIf(e -> Long.parseLong(e.getValue()[1]) < now);
        db.tx(() -> {
            db.update("DELETE FROM resets");
            for (var e : resets.entrySet()) db.update("INSERT INTO resets(hash,user,expires) VALUES(?,?,?)", e.getKey(), e.getValue()[0], Long.parseLong(e.getValue()[1]));
            return null;
        });
    }
    /** Creates a single-use link token (valid 30 minutes). Only a hash of it is kept. Any older token for the user is cancelled. */
    synchronized String createReset(String name) {
        String token = token(32);
        resets.values().removeIf(v -> v[0].equalsIgnoreCase(name));
        resets.put(Audit.sha(token), new String[]{name.toLowerCase(), String.valueOf(System.currentTimeMillis() + RESET_MS)});
        saveResets();
        return token;
    }
    synchronized Optional<String> resetUser(String token) {
        if (token == null || !token.matches("[0-9a-f]{64}")) return Optional.empty();
        String[] v = resets.get(Audit.sha(token));
        if (v == null || Long.parseLong(v[1]) < System.currentTimeMillis()) return Optional.empty();
        return find(v[0]).map(User::name);
    }
    synchronized void consumeReset(String token) { resets.remove(Audit.sha(token)); saveResets(); }
    /** True when this key has already received 'max' reset e-mails in the last hour; otherwise records the attempt. */
    boolean tooManyEmails(String key, int max) {
        ArrayDeque<Long> q = sendTimes.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            long now = System.currentTimeMillis();
            while (!q.isEmpty() && now - q.peekFirst() > 3600_000) q.pollFirst();
            if (q.size() >= max) return true;
            q.addLast(now); return false;
        }
    }

    // ---------- sessions ----------
    record Started(String id, Session session) {}
    Started start(String user) {
        Session s = new Session(user, token(16));
        String id = token(24);
        sessions.put(id, s);
        return new Started(id, s);
    }
    Session session(String id) { return session(id, true); }
    /** touch=false checks the session without extending it (used for automatic background refreshes). */
    Session session(String id, boolean touch) {
        if (id == null) return null;
        Session s = sessions.get(id);
        if (s == null) return null;
        long now = System.currentTimeMillis();
        if (now - s.last > IDLE_MS || now - s.created > MAX_MS) { sessions.remove(id); return null; }
        if (touch) s.last = now;
        return s;
    }
    void end(String id) { if (id != null) sessions.remove(id); }

    // ---------- lockouts ----------
    long lockedMs(String key) {
        Lock l = locks.get(key);
        if (l == null) return 0;
        long left = l.until - System.currentTimeMillis();
        if (left <= 0 && l.until != 0) { locks.remove(key); return 0; }
        return Math.max(left, 0);
    }
    void fail(String key, int maxFails, long lockMs) {
        Lock l = locks.computeIfAbsent(key, k -> new Lock());
        synchronized (l) { if (++l.fails >= maxFails) { l.until = System.currentTimeMillis() + lockMs; l.fails = 0; } }
    }
    void clear(String key) { locks.remove(key); }
}
