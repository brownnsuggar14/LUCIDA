package com.twellium;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static com.twellium.Html.*;

/** Twellium job and finance tracker: a small web server with sign-in, registration and password reset. */
public final class App {
    private final Store store;
    private final Auth auth;
    private final Audit audit;
    private final Mailer mailer;
    private final Brand brand;
    private final Live live;
    private final Backup backup;
    private final ExecutorService mailPool = Executors.newFixedThreadPool(2);
    private static final String[] SOURCES = {"Invoice sheet", "Proforma", "Email invoice", "Manual"};

    App(Store store, Auth auth, Audit audit, Mailer mailer, Brand brand, Live live, Backup backup) {
        this.store = store; this.auth = auth; this.audit = audit; this.mailer = mailer; this.brand = brand; this.live = live; this.backup = backup;
    }
    private void notify(Req r, String type, String ref, String text) { live.publish(type, ref, r.session != null ? r.session.user : "", text); }

    private void log(Req r, String action, String target, String details) { audit.log(r.session != null ? r.session.user : "-", r.ip, action, target, details); }

    public static void main(String[] args) throws Exception {
        String data = System.getProperty("twellium.data", "data");
        int port = Integer.getInteger("twellium.port", 8080);
        boolean pub = Boolean.getBoolean("twellium.public");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--data" -> data = args[++i];
                case "--public" -> pub = true;
                default -> { System.err.println("Usage: java -jar twellium.jar [--port 8080] [--data data] [--public]"); System.exit(1); }
            }
        }
        Path dir = Path.of(data);
        Db db = new Db(dir);
        Audit auditTrail = new Audit(db);
        Store dataStore = new Store(db, dir);
        Backup backupService = new Backup(db, auditTrail, dir);
        App app = new App(dataStore, new Auth(db), auditTrail, new Mailer(dir), new Brand(dir), new Live(), backupService);
        InetAddress bind = pub ? InetAddress.getByName("0.0.0.0") : InetAddress.getLoopbackAddress();
        HttpServer server = HttpServer.create(new InetSocketAddress(bind, port), 0);
        server.createContext("/", app::handle);
        server.setExecutor(new ThreadPoolExecutor(8, 256, 60, TimeUnit.SECONDS, new SynchronousQueue<>()));   // live pages hold a thread each
        server.start();
        System.out.println("Twellium tracker running on http://" + (pub ? "<this-computer>" : "localhost") + ":" + port);
        System.out.println("Data folder: " + dir.toAbsolutePath() + "  (database: twellium.db)");
        System.out.println("Backups: " + (backupService.configured() ? backupService.folder() + " daily at " + backupService.time() + ", keeping " + backupService.keep() : "not set up (see backup.properties.example)"));
        System.out.println("E-mail: " + app.mailer.describe());
        if (pub) System.out.println("WARNING: --public lets other computers connect over plain HTTP. Use it only on a trusted network or behind HTTPS.");
        System.out.println("Press Ctrl+C to stop.");
    }

    // =====================================================================
    //  Request handling
    // =====================================================================
    static final class Req {
        final HttpExchange ex; final String method, path, ip;
        final Map<String, String> q = new HashMap<>(), f = new HashMap<>(), cookies = new HashMap<>();
        final List<String> setCookies = new ArrayList<>();
        Auth.Session session; String sid, anon; boolean sent;
        Req(HttpExchange ex) { this.ex = ex; this.method = ex.getRequestMethod(); this.path = ex.getRequestURI().getPath(); this.ip = ex.getRemoteAddress().getAddress().getHostAddress(); }
        String q(String k) { return q.getOrDefault(k, ""); }
        String f(String k) { return f.getOrDefault(k, "").trim(); }
        String raw(String k) { return f.getOrDefault(k, ""); }
    }

    private static void parseInto(String s, Map<String, String> out) {
        if (s == null || s.isEmpty()) return;
        int n = 0;
        for (String part : s.split("&")) {
            if (++n > 300) break;
            int i = part.indexOf('=');
            String k = URLDecoder.decode(i < 0 ? part : part.substring(0, i), StandardCharsets.UTF_8);
            String v = i < 0 ? "" : URLDecoder.decode(part.substring(i + 1), StandardCharsets.UTF_8);
            if (!k.isEmpty() && v.length() <= 5000) out.putIfAbsent(k, v);
        }
    }

    void handle(HttpExchange ex) {
        Req r = null;
        try {
            r = new Req(ex);
            parseInto(ex.getRequestURI().getRawQuery(), r.q);
            if (r.method.equals("POST")) parseInto(new String(ex.getRequestBody().readNBytes(200_000), StandardCharsets.UTF_8), r.f);
            for (String h : ex.getRequestHeaders().getOrDefault("Cookie", List.of()))
                for (String c : h.split(";")) { int i = c.indexOf('='); if (i > 0) r.cookies.putIfAbsent(c.substring(0, i).trim(), c.substring(i + 1).trim()); }
            r.sid = r.cookies.get("sid");
            r.session = auth.session(r.sid, !"1".equals(ex.getRequestHeaders().getFirst("X-Live")));
            String a = r.cookies.get("anon");
            if (a != null && a.matches("[0-9a-f]{32}")) r.anon = a;
            else { r.anon = auth.token(16); r.setCookies.add("anon=" + r.anon + "; Path=/; HttpOnly; SameSite=Strict"); }
            route(r);
        } catch (Throwable t) {
            System.err.println("Error handling " + (r == null ? "?" : r.method + " " + r.path) + ": " + t);
            try { if (r != null && !r.sent) send(r, 500, layout(r, "Error", "<div class='card'><h1>Something went wrong</h1><p>The request could not be completed. Please go back and try again.</p></div>")); } catch (Throwable ignored) { }
        } finally { ex.close(); }
    }

    private void send(Req r, int status, String html) throws IOException {
        byte[] b = html.getBytes(StandardCharsets.UTF_8);
        sendBytes(r, status, "text/html; charset=utf-8", b, null);
    }
    private static void securityHeaders(HttpExchange ex) {
        var h = ex.getResponseHeaders();
        h.set("Cache-Control", "no-store");
        h.set("X-Content-Type-Options", "nosniff");
        h.set("X-Frame-Options", "DENY");
        h.set("Referrer-Policy", "same-origin");
        h.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; connect-src 'self'; style-src 'unsafe-inline'; img-src data:; form-action 'self'; frame-ancestors 'none'; base-uri 'none'");
    }
    private void sendBytes(Req r, int status, String type, byte[] b, String disposition) throws IOException {
        var h = r.ex.getResponseHeaders();
        h.set("Content-Type", type);
        securityHeaders(r.ex);
        if (disposition != null) h.set("Content-Disposition", disposition);
        for (String c : r.setCookies) h.add("Set-Cookie", c);
        r.sent = true;
        r.ex.sendResponseHeaders(status, b.length);
        r.ex.getResponseBody().write(b);
    }
    private void redirect(Req r, String loc) throws IOException {
        r.ex.getResponseHeaders().set("Location", loc);
        for (String c : r.setCookies) r.ex.getResponseHeaders().add("Set-Cookie", c);
        r.ex.getResponseHeaders().set("Cache-Control", "no-store");
        r.sent = true;
        r.ex.sendResponseHeaders(303, -1);
    }
    private static String enc(String s) { return java.net.URLEncoder.encode(s, StandardCharsets.UTF_8); }
    private void back(Req r, String path, String msg, boolean err) throws IOException {
        redirect(r, path + (path.contains("?") ? "&" : "?") + (err ? "err=" : "msg=") + enc(msg));
    }

    private String csrfToken(Req r) { return r.session != null ? r.session.csrf : r.anon; }
    private String csrf(Req r) { return "<input type='hidden' name='_csrf' value='" + csrfToken(r) + "'>"; }
    private boolean csrfOk(Req r) {
        String t = r.f.get("_csrf");
        if (t == null) return false;
        String expected = r.session != null ? r.session.csrf : r.cookies.get("anon");
        return expected != null && MessageDigest.isEqual(t.getBytes(StandardCharsets.UTF_8), expected.getBytes(StandardCharsets.UTF_8));
    }

    private void route(Req r) throws IOException {
        String p = r.path; boolean post = r.method.equals("POST");
        if (!post && !r.method.equals("GET")) { sendBytes(r, 405, "text/plain; charset=utf-8", "Method not allowed".getBytes(), null); return; }
        // ---- public pages ----
        switch (p) {
            case "/app.js" -> { sendBytes(r, 200, "application/javascript; charset=utf-8", Assets.APP_JS.getBytes(StandardCharsets.UTF_8), null); return; }
            case "/health" -> { sendBytes(r, 200, "text/plain; charset=utf-8", "ok".getBytes(), null); return; }
            case "/login" -> { if (post) doLogin(r); else loginPage(r, null); return; }
            case "/register" -> { if (post) doRegister(r); else registerPage(r, null, null); return; }
            case "/forgot" -> { if (post) doForgotStart(r); else if (r.q("method").equals("question")) forgotPage(r, null, null); else forgotChoice(r, null); return; }
            case "/forgot/email" -> { if (post) doForgotEmail(r); else redirect(r, "/forgot"); return; }
            case "/reset" -> { if (post) doResetLink(r); else resetLinkPage(r, r.q("token"), null); return; }
            case "/forgot/reset" -> { if (post) doForgotReset(r); else redirect(r, "/forgot"); return; }
            case "/logout" -> {
                if (!post) { redirect(r, "/"); return; }
                if (csrfOk(r)) { if (r.session != null) log(r, "LOGOUT", r.session.user, ""); auth.end(r.sid); }
                r.setCookies.add("sid=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
                redirect(r, "/login?msg=" + enc("You have been signed out.")); return;
            }
            default -> { }
        }
        // ---- everything below needs a signed-in user ----
        if (r.session == null) { redirect(r, "/login"); return; }
        Auth.User me = auth.find(r.session.user).orElse(null);
        if (me == null) { auth.end(r.sid); redirect(r, "/login"); return; }
        if (me.mustChange() && !p.startsWith("/account")) { redirect(r, "/account?force=1"); return; }
        if (post && !csrfOk(r)) { send(r, 403, layout(r, "Blocked", "<div class='card'><h1>Request blocked</h1><p>The security token was missing or out of date. Go back, reload the page and try again.</p></div>")); return; }
        switch (p) {
            case "/" -> dashboard(r);
            case "/jobs" -> jobsPage(r);
            case "/job" -> jobPage(r);
            case "/job/new" -> { if (post) createJob(r); else newJobPage(r, null); }
            case "/job/update" -> { if (post) updateJob(r); else redirect(r, "/jobs"); }
            case "/charge/add" -> { if (post) addCharge(r); else redirect(r, "/jobs"); }
            case "/charge/update" -> { if (post) updateCharge(r); else redirect(r, "/jobs"); }
            case "/charge/delete" -> { if (post) deleteCharge(r); else redirect(r, "/jobs"); }
            case "/status" -> statusPage(r);
            case "/statement" -> statementPage(r);
            case "/tran/add" -> { if (post) addTran(r); else redirect(r, "/statement"); }
            case "/tran/delete" -> { if (post) deleteTran(r); else redirect(r, "/statement"); }
            case "/rates" -> ratesPage(r);
            case "/export/jobs.csv" -> exportJobs(r);
            case "/account" -> accountPage(r, me, null);
            case "/account/password" -> { if (post) changePassword(r, me); else redirect(r, "/account"); }
            case "/account/question" -> { if (post) changeQuestion(r, me); else redirect(r, "/account"); }
            case "/account/email" -> { if (post) changeEmail(r, me); else redirect(r, "/account"); }
            case "/audit" -> { if (!me.admin()) deny(r); else auditPage(r); }
            case "/events" -> { securityHeaders(r.ex); r.sent = true; live.stream(r.ex, auth, r.sid, me.name()); }
            case "/admin/backup" -> { if (!me.admin()) deny(r); else backupPage(r); }
            case "/admin/backup/run" -> { if (!me.admin() || !post) deny(r); else runBackup(r, me); }
            case "/admin/backup/download" -> { if (!me.admin()) deny(r); else downloadBackup(r, me); }
            case "/audit.csv" -> { if (!me.admin()) deny(r); else auditCsv(r); }
            case "/admin/testmail" -> { if (!me.admin() || !post) deny(r); else testMail(r, me); }
            case "/admin/users" -> { if (!me.admin()) deny(r); else usersPage(r, me, null); }
            case "/admin/reset" -> { if (!me.admin() || !post) deny(r); else adminReset(r, me); }
            case "/admin/delete" -> { if (!me.admin() || !post) deny(r); else adminDelete(r, me); }
            case "/admin/role" -> { if (!me.admin() || !post) deny(r); else adminRole(r, me); }
            default -> send(r, 404, layout(r, "Not found", "<div class='card'><h1>Page not found</h1><p><a href='/'>Back to the dashboard</a></p></div>"));
        }
    }
    private void deny(Req r) throws IOException { send(r, 403, layout(r, "Not allowed", "<div class='card'><h1>Not allowed</h1><p>Only an administrator can do that.</p></div>")); }

    // =====================================================================
    //  Layout
    // =====================================================================
    private static final String[][] NAV = {
        {"/", "Dashboard", "dashboard", "Overview"}, {"/jobs", "Jobs", "jobs", "Work"}, {"/status", "Charge status", "status", "Work"},
        {"/statement", "Statement", "statement", "Work"}, {"/rates", "Rates", "rates", "Work"}, {"/admin/users", "Users", "users", "Admin"}, {"/audit", "Audit trail", "audit", "Admin"}, {"/admin/backup", "Backups", "download", "Admin"}
    };
    private static boolean active(String path, String href) {
        if (href.equals("/")) return path.equals("/");
        if (href.equals("/jobs")) return path.startsWith("/job");
        return path.startsWith(href);
    }
    private String layout(Req r, String title, String body) {
        Auth.User u = r.session == null ? null : auth.find(r.session.user).orElse(null);
        String fav = "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 32 32'%3E%3Crect width='32' height='32' rx='8' fill='%23" + brand.color.substring(1)
            + "'/%3E%3Ctext x='16' y='23' font-family='Arial' font-size='19' font-weight='700' text-anchor='middle' fill='white'%3E" + brand.initial() + "%3C/text%3E%3C/svg%3E";
        StringBuilder sb = new StringBuilder("<!doctype html><html lang='en'><head><meta charset='utf-8'><meta name='viewport' content='width=device-width,initial-scale=1'><title>")
            .append(esc(title)).append(" &middot; ").append(esc(brand.name)).append("</title><link rel='icon' href=\"").append(fav).append("\"><style>").append(CSS)
            .append(":root{--accent:").append(brand.color).append("}</style>").append(u != null ? "<meta name='live-user' content='" + esc(u.name()) + "'>" : "").append("</head><body><a class='skip' href='#main'>Skip to content</a>");
        String flash = "";
        if (!r.q("msg").isEmpty()) flash += "<div class='msg good'>" + icon("check") + "<div>" + esc(r.q("msg")) + "</div></div>";
        if (!r.q("err").isEmpty()) flash += "<div class='msg err'>" + icon("alert") + "<div>" + esc(r.q("err")) + "</div></div>";
        String year = String.valueOf(LocalDate.now().getYear());
        String logo = "<div class='brand'><span class='logo'>" + esc(brand.initial()) + "</span><div><b>" + esc(brand.name) + "</b><small>" + esc(brand.tagline) + "</small></div></div>";
        if (u == null) {
            sb.append("<div class='authwrap'><aside class='hero'>").append(logo).append("<div><h2>Every job, every charge, one clear picture.</h2><p>Track clearing jobs by BL and invoice, see what is paid and what is outstanding, and keep a full record of every change.</p><ul>")
              .append("<li><i>").append(icon("jobs")).append("</i><div><b>Jobs by BL and invoice</b><span>Search any shipment in seconds.</span></div></li>")
              .append("<li><i>").append(icon("chart")).append("</i><div><b>Clear financial position</b><span>Charges, tax, advances and balances at a glance.</span></div></li>")
              .append("<li><i>").append(icon("audit")).append("</i><div><b>Complete audit trail</b><span>Who changed what, and when, with tamper detection.</span></div></li></ul></div>")
              .append("<small>&copy; ").append(year).append(" ").append(esc(brand.name)).append("</small></aside><section class='authpane'><div id='main'>").append(flash).append(body).append("</div></section></div></body></html>");
            return sb.toString();
        }
        sb.append("<div class='app'><aside class='side'>").append(logo);
        if (!u.mustChange()) {
            sb.append("<nav aria-label='Main'>"); String section = "";
            for (String[] n : NAV) {
                if (n[3].equals("Admin") && !u.admin()) continue;
                if (!n[3].equals(section)) { section = n[3]; sb.append("<h6>").append(esc(section)).append("</h6>"); }
                sb.append("<a href='").append(n[0]).append("'").append(active(r.path, n[0]) ? " class='on' aria-current='page'" : "").append(">").append(icon(n[2])).append(esc(n[1])).append("</a>");
            }
            sb.append("<h6>Me</h6><a href='/account'").append(r.path.startsWith("/account") ? " class='on'" : "").append(">").append(icon("account")).append("Account</a></nav>");
        }
        sb.append("<div class='me'><span class='avatar'>").append(esc(initials(u.name()))).append("</span><div class='who'><b>").append(esc(u.name())).append("</b><a href='/account'>").append(esc(u.role())).append("</a></div>")
          .append("<span id='live' class='live' title='Live updates'></span><form method='post' action='/logout'>").append(csrf(r)).append("<button class='iconbtn' type='submit' title='Sign out' aria-label='Sign out'>").append(icon("logout")).append("</button></form></div></aside>")
          .append("<div class='content'><main id='main'>").append(flash).append(body).append("</main><footer class='foot'><span>&copy; ").append(year).append(" ").append(esc(brand.name))
          .append("</span><span>Times in audit trail are UTC &middot; v2.0</span></footer></div></div>").append(u.mustChange() ? "" : "<script src='/app.js' defer></script>").append("</body></html>");
        return sb.toString();
    }
    private String err(String m) { return m == null ? "" : "<div class='msg err'>" + icon("alert") + "<div>" + esc(m) + "</div></div>"; }
    private static String head(String title, String sub, String actions) {
        return "<div class='head'><div><h1>" + title + "</h1>" + (sub == null || sub.isEmpty() ? "" : "<p class='sub'>" + sub + "</p>") + "</div>" + (actions == null || actions.isEmpty() ? "" : "<div class='actions'>" + actions + "</div>") + "</div>";
    }

    // =====================================================================
    //  Sign in, register, reset
    // =====================================================================
    private void loginPage(Req r, String error) throws IOException {
        if (r.session != null) { redirect(r, "/"); return; }
        send(r, 200, layout(r, "Sign in", "<div class='card auth'><h1>Welcome back</h1><p class='lead'>Sign in to your account.</p>" + err(error) + "<form method='post' action='/login'>" + csrf(r)
            + "<label>Username</label><input name='username' autocomplete='username' maxlength='30' required autofocus>"
            + "<label>Password</label><input type='password' name='password' autocomplete='current-password' maxlength='100' required>"
            + "<button type='submit'>Sign in</button></form><div class='links'><a href='/register'>Create an account</a> &nbsp;|&nbsp; <a href='/forgot'>Forgot password?</a></div></div>"));
    }
    private void doLogin(Req r) throws IOException {
        if (!csrfOk(r)) { loginPage(r, "The page expired. Please try again."); return; }
        String user = r.f("username"), pw = r.raw("password");
        String k1 = "login|" + user.toLowerCase() + "|" + r.ip, k2 = "loginuser|" + user.toLowerCase();
        long wait = Math.max(auth.lockedMs(k1), auth.lockedMs(k2));
        if (wait > 0) { audit.log("-", r.ip, "LOGIN_LOCKED", user, "sign-in blocked while locked"); loginPage(r, "Too many failed attempts. Try again in " + (wait / 60000 + 1) + " minute(s)."); return; }
        if (auth.verify(user, pw)) {
            auth.clear(k1); auth.clear(k2);
            Auth.Started s = auth.start(auth.find(user).get().name());
            audit.log(auth.find(user).get().name(), r.ip, "LOGIN_OK", auth.find(user).get().name(), "");
            r.setCookies.add("sid=" + s.id() + "; Path=/; HttpOnly; SameSite=Strict");
            redirect(r, auth.find(user).get().mustChange() ? "/account?force=1" : "/");
        } else {
            auth.fail(k1, 5, 5 * 60_000L); auth.fail(k2, 15, 5 * 60_000L);
            audit.log("-", r.ip, "LOGIN_FAIL", user, "wrong username or password");
            loginPage(r, "Incorrect username or password.");
        }
    }

    private void registerPage(Req r, String error, Map<String, String> keep) throws IOException {
        if (r.session != null) { redirect(r, "/"); return; }
        Map<String, String> k = keep == null ? Map.of() : keep;
        StringBuilder q = new StringBuilder();
        int sel = k.containsKey("question") ? Integer.parseInt(k.get("question")) : 0;
        for (int i = 0; i < Auth.QUESTIONS.length; i++) q.append("<option value='").append(i).append("'").append(i == sel ? " selected" : "").append(">").append(esc(Auth.QUESTIONS[i])).append("</option>");
        send(r, 200, layout(r, "Create account", "<div class='card auth'><h1>Create your account</h1><p class='lead'>It only takes a minute.</p>" + err(error)
            + (auth.hasUsers() ? "" : "<p class='muted'>This is the first account, so it will be the administrator.</p>")
            + "<form method='post' action='/register'>" + csrf(r)
            + "<label>Username (3-30 letters, numbers, . _ -)</label><input name='username' autocomplete='username' maxlength='30' required value='" + esc(k.getOrDefault("username", "")) + "'>"
            + "<label>Password (8+ characters, with a letter and a number)</label><input type='password' name='password' autocomplete='new-password' maxlength='100' required>"
            + "<label>Confirm password</label><input type='password' name='confirm' autocomplete='new-password' maxlength='100' required>"
            + "<label>E-mail address (used to send you a password reset link)</label><input type='email' name='email' autocomplete='email' maxlength='120' value='" + esc(k.getOrDefault("email", "")) + "'>"
            + "<label>Security question (backup way to reset your password)</label><select name='question'>" + q + "</select>"
            + "<label>Answer</label><input name='answer' maxlength='80' required autocomplete='off'>"
            + "<button type='submit'>Create account</button></form><div class='links'><a href='/login'>Back to sign in</a></div></div>"));
    }
    private void doRegister(Req r) throws IOException {
        Map<String, String> keep = new HashMap<>(); keep.put("username", r.f("username")); keep.put("email", r.f("email")); keep.put("question", "0");
        if (!csrfOk(r)) { registerPage(r, "The page expired. Please try again.", keep); return; }
        int q; try { q = Integer.parseInt(r.f("question")); } catch (Exception e) { q = -1; }
        keep.put("question", String.valueOf(Math.max(q, 0)));
        if (!r.raw("password").equals(r.raw("confirm"))) { registerPage(r, "The two passwords do not match.", keep); return; }
        boolean first = !auth.hasUsers();
        String e = auth.register(r.f("username"), r.f("email"), r.raw("password"), q, r.raw("answer"));
        if (e != null) { registerPage(r, e, keep); return; }
        audit.log(r.f("username"), r.ip, "REGISTER", r.f("username"), (first ? "administrator; " : "") + (r.f("email").isEmpty() ? "no e-mail" : "e-mail given"));
        redirect(r, "/login?msg=" + enc("Account created. You can sign in now."));
    }


    // ---- reset by e-mailed link ----
    private void forgotChoice(Req r, String error) throws IOException {
        send(r, 200, layout(r, "Reset password", "<div class='card auth'><h1>Reset password</h1>" + err(error)
            + (mailer.configured() ? "<form method='post' action='/forgot/email'>" + csrf(r)
            + "<label>Username or e-mail address</label><input name='identifier' maxlength='120' required autofocus><button type='submit'>E-mail me a reset link</button></form>"
            + "<p class='muted'>If an account matches, we send a link that works once and expires in 30 minutes.</p>"
            : "<div class='msg err'>E-mailed reset links are not set up on this server yet.</div>")
            + "<div class='links'><a href='/forgot?method=question'>Use my security question instead</a><br><br><a href='/login'>Back to sign in</a></div></div>"));
    }
    private void doForgotEmail(Req r) throws IOException {
        if (!csrfOk(r)) { forgotChoice(r, "The page expired. Please try again."); return; }
        if (!mailer.configured()) { forgotChoice(r, null); return; }
        String id = r.f("identifier");
        Optional<Auth.User> u = auth.find(id);
        if (u.isEmpty()) u = auth.findByEmail(id);
        String note = "no matching account";
        if (!auth.tooManyEmails("mailip|" + r.ip, 10) && u.isPresent()) {
            Auth.User user = u.get();
            if (user.email().isEmpty()) note = "account has no e-mail address";
            else if (auth.tooManyEmails("mail|" + user.name().toLowerCase(), 3)) note = "too many requests for this account";
            else {
                String token = auth.createReset(user.name());
                String link = mailer.baseUrl() + "/reset?token=" + token;
                String to = user.email(), name = user.name(), ip = r.ip;
                note = "reset link e-mailed";
                mailPool.submit(() -> {
                    try {
                        mailer.send(to, "Reset your Twellium tracker password",
                            "Hello " + name + ",\r\n\r\nSomeone asked to reset the password for your Twellium tracker account.\r\n\r\nOpen this link within 30 minutes to choose a new password (it works once):\r\n"
                            + link + "\r\n\r\nIf you did not ask for this, ignore this e-mail; your password has not changed.\r\n");
                        audit.log(name, ip, "RESET_EMAIL_SENT", name, "");
                    } catch (Exception e) { audit.log(name, ip, "RESET_EMAIL_FAILED", name, String.valueOf(e.getMessage())); }
                });
            }
        }
        audit.log("-", r.ip, "RESET_REQUEST", cap(id, 60), note);
        send(r, 200, layout(r, "Check your e-mail", "<div class='card auth'><h1>Check your e-mail</h1><p>If an account matches, a reset link is on its way. It works once and expires in 30 minutes.</p>"
            + "<p class='muted'>Nothing arrived? Check the spam folder, or <a href='/forgot?method=question'>use your security question</a>.</p><div class='links'><a href='/login'>Back to sign in</a></div></div>"));
    }
    private void resetLinkPage(Req r, String token, String error) throws IOException {
        Optional<String> u = auth.resetUser(token);
        if (u.isEmpty()) {
            send(r, 400, layout(r, "Link not valid", "<div class='card auth'><h1>Link not valid</h1><p>This reset link is invalid, has already been used, or has expired.</p><div class='links'><a href='/forgot'>Ask for a new link</a></div></div>"));
            return;
        }
        send(r, 200, layout(r, "Choose a new password", "<div class='card auth'><h1>Choose a new password</h1><p class='muted'>Account: " + esc(u.get()) + "</p>" + err(error)
            + "<form method='post' action='/reset'>" + csrf(r) + "<input type='hidden' name='token' value='" + esc(token) + "'>"
            + "<label>New password</label><input type='password' name='password' autocomplete='new-password' maxlength='100' required autofocus>"
            + "<label>Confirm new password</label><input type='password' name='confirm' autocomplete='new-password' maxlength='100' required>"
            + "<button type='submit'>Set new password</button></form></div>"));
    }
    private void doResetLink(Req r) throws IOException {
        String token = r.f("token");
        if (!csrfOk(r)) { resetLinkPage(r, token, "The page expired. Please try again."); return; }
        Optional<String> u = auth.resetUser(token);
        if (u.isEmpty()) { resetLinkPage(r, token, null); return; }
        if (!r.raw("password").equals(r.raw("confirm"))) { resetLinkPage(r, token, "The two passwords do not match."); return; }
        String e = Auth.checkPassword(r.raw("password"), u.get());
        if (e != null) { resetLinkPage(r, token, e); return; }
        auth.setPassword(u.get(), r.raw("password"), false);
        auth.consumeReset(token);
        audit.log(u.get(), r.ip, "PASSWORD_RESET_DONE", u.get(), "by e-mailed link");
        Auth.User user = auth.find(u.get()).get();
        if (mailer.configured() && !user.email().isEmpty()) {
            String to = user.email(), name = user.name();
            mailPool.submit(() -> { try { mailer.send(to, "Your Twellium tracker password was changed", "Hello " + name + ",\r\n\r\nYour password was just changed using a reset link. If this was not you, contact an administrator straight away.\r\n"); } catch (Exception ignored) { } });
        }
        redirect(r, "/login?msg=" + enc("Password changed. Sign in with your new password."));
    }

    private void forgotPage(Req r, String error, String username) throws IOException {
        if (username == null) {
            send(r, 200, layout(r, "Reset password", "<div class='card auth'><h1>Reset password</h1>" + err(error) + "<form method='post' action='/forgot'>" + csrf(r)
                + "<label>Username</label><input name='username' maxlength='30' required autofocus><button type='submit'>Continue</button></form>"
                + "<div class='links'><a href='/forgot'>E-mail me a reset link instead</a><br><br><a href='/login'>Back to sign in</a></div><p class='muted'>You will be asked the security question you chose when you registered. If you cannot answer it, ask an administrator to reset your password.</p></div>"));
        } else {
            send(r, 200, layout(r, "Reset password", "<div class='card auth'><h1>Reset password</h1>" + err(error) + "<form method='post' action='/forgot/reset'>" + csrf(r)
                + "<input type='hidden' name='username' value='" + esc(username) + "'>"
                + "<label>" + esc(Auth.QUESTIONS[auth.questionFor(username)]) + "</label><input name='answer' maxlength='80' required autocomplete='off' autofocus>"
                + "<label>New password</label><input type='password' name='password' autocomplete='new-password' maxlength='100' required>"
                + "<label>Confirm new password</label><input type='password' name='confirm' autocomplete='new-password' maxlength='100' required>"
                + "<button type='submit'>Reset password</button></form><div class='links'><a href='/login'>Back to sign in</a></div></div>"));
        }
    }
    private void doForgotStart(Req r) throws IOException {
        if (!csrfOk(r)) { forgotPage(r, "The page expired. Please try again.", null); return; }
        forgotPage(r, null, r.f("username"));
    }
    private void doForgotReset(Req r) throws IOException {
        String user = r.f("username");
        if (!csrfOk(r)) { forgotPage(r, "The page expired. Please try again.", null); return; }
        String k1 = "reset|" + user.toLowerCase() + "|" + r.ip, k2 = "resetuser|" + user.toLowerCase();
        long wait = Math.max(auth.lockedMs(k1), auth.lockedMs(k2));
        if (wait > 0) { forgotPage(r, "Too many attempts. Try again in " + (wait / 60000 + 1) + " minute(s).", user); return; }
        Optional<Auth.User> u = auth.find(user);
        if (u.isEmpty() || !auth.verifyAnswer(u.get(), r.raw("answer"))) {
            auth.fail(k1, 5, 15 * 60_000L); auth.fail(k2, 10, 15 * 60_000L);
            audit.log("-", r.ip, "PASSWORD_RESET_FAIL", user, "wrong security answer");
            forgotPage(r, "The answer is incorrect, or the username is not recognised.", user); return;
        }
        if (!r.raw("password").equals(r.raw("confirm"))) { forgotPage(r, "The two passwords do not match.", user); return; }
        String e = Auth.checkPassword(r.raw("password"), u.get().name());
        if (e != null) { forgotPage(r, e, user); return; }
        auth.clear(k1); auth.clear(k2);
        auth.setPassword(u.get().name(), r.raw("password"), false);
        audit.log(u.get().name(), r.ip, "PASSWORD_RESET_DONE", u.get().name(), "by security question");
        redirect(r, "/login?msg=" + enc("Password changed. Sign in with your new password."));
    }

    // =====================================================================
    //  Account and administration
    // =====================================================================
    private void accountPage(Req r, Auth.User me, String error) throws IOException {
        StringBuilder q = new StringBuilder();
        for (int i = 0; i < Auth.QUESTIONS.length; i++) q.append("<option value='").append(i).append("'").append(i == me.question() ? " selected" : "").append(">").append(esc(Auth.QUESTIONS[i])).append("</option>");
        String force = me.mustChange() || r.q("force").equals("1") ? "<div class='msg err'>You must choose a new password before you continue.</div>" : "";
        send(r, 200, layout(r, "Account", head("My account", esc(me.name()) + " &middot; " + esc(me.role()), "") + force + err(error)
            + "<div class='card'><h2>Change password</h2><form method='post' action='/account/password'>" + csrf(r)
            + "<div class='row'><div><label>Current password</label><input type='password' name='current' autocomplete='current-password' maxlength='100' required></div>"
            + "<div><label>New password</label><input type='password' name='password' autocomplete='new-password' maxlength='100' required></div>"
            + "<div><label>Confirm new password</label><input type='password' name='confirm' autocomplete='new-password' maxlength='100' required></div>"
            + "<div><button type='submit'>Change password</button></div></div></form></div>"
            + (me.mustChange() ? "" : "<div class='card'><h2>E-mail address</h2><p class='muted'>Used to send you a password reset link. "
            + (mailer.configured() ? "" : "(E-mailed links are not set up on this server yet.) ") + "Currently: " + (me.email().isEmpty() ? "none" : esc(me.email())) + "</p><form method='post' action='/account/email'>" + csrf(r)
            + "<div class='row'><div><label>E-mail address (leave blank to remove)</label><input type='email' name='email' maxlength='120' value='" + esc(me.email()) + "'></div>"
            + "<div><label>Your password</label><input type='password' name='current' maxlength='100' required></div><div><button type='submit'>Save</button></div></div></form></div>"
            + "<div class='card'><h2>Security question</h2><p class='muted'>Used if you forget your password.</p><form method='post' action='/account/question'>" + csrf(r)
            + "<div class='row'><div><label>Question</label><select name='question'>" + q + "</select></div>"
            + "<div><label>New answer</label><input name='answer' maxlength='80' required autocomplete='off'></div>"
            + "<div><label>Your password</label><input type='password' name='current' maxlength='100' required></div>"
            + "<div><button type='submit'>Save</button></div></div></form></div>")));
    }
    private void changePassword(Req r, Auth.User me) throws IOException {
        if (!auth.verify(me.name(), r.raw("current"))) { accountPage(r, me, "Your current password is incorrect."); return; }
        if (!r.raw("password").equals(r.raw("confirm"))) { accountPage(r, me, "The two new passwords do not match."); return; }
        String e = Auth.checkPassword(r.raw("password"), me.name());
        if (e != null) { accountPage(r, me, e); return; }
        auth.setPassword(me.name(), r.raw("password"), false);
        log(r, "PASSWORD_CHANGE", me.name(), "changed by the user");
        r.setCookies.add("sid=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
        redirect(r, "/login?msg=" + enc("Password changed. Please sign in again."));
    }
    private void changeQuestion(Req r, Auth.User me) throws IOException {
        if (!auth.verify(me.name(), r.raw("current"))) { accountPage(r, me, "Your password is incorrect."); return; }
        int q; try { q = Integer.parseInt(r.f("question")); } catch (Exception e) { q = -1; }
        if (q < 0 || q >= Auth.QUESTIONS.length || Auth.norm(r.raw("answer")).length() < 2) { accountPage(r, me, "Choose a question and give an answer."); return; }
        auth.setQuestion(me.name(), q, r.raw("answer"));
        log(r, "QUESTION_CHANGE", me.name(), "");
        back(r, "/account", "Security question updated.", false);
    }
    private void changeEmail(Req r, Auth.User me) throws IOException {
        if (!auth.verify(me.name(), r.raw("current"))) { accountPage(r, me, "Your password is incorrect."); return; }
        String e = auth.setEmail(me.name(), r.f("email"));
        if (e != null) { accountPage(r, me, e); return; }
        log(r, "EMAIL_CHANGE", me.name(), r.f("email").isEmpty() ? "removed" : "set");
        back(r, "/account", r.f("email").isEmpty() ? "E-mail address removed." : "E-mail address saved.", false);
    }

    private void usersPage(Req r, Auth.User me, String revealTemp) throws IOException {
        StringBuilder sb = new StringBuilder(head("Users", "Accounts, roles and e-mail for reset links", "")).append(revealTemp == null ? "" : revealTemp)
            .append("<div class='card scroll'><table><tr><th>Username</th><th>E-mail</th><th>Role</th><th>Created</th><th>Actions</th></tr>");
        for (Auth.User u : auth.list()) {
            sb.append("<tr><td>").append(esc(u.name())).append(u.mustChange() ? " <span class='muted'>(must change password)</span>" : "").append("</td><td>").append(esc(u.email())).append("</td><td>").append(esc(u.role()))
              .append("</td><td>").append(date(u.created())).append("</td><td>");
            sb.append(userForm(r, "/admin/reset", u.name(), "Reset password", "sm", "return confirm(null)"));
            if (!u.name().equalsIgnoreCase(me.name())) {
                sb.append(" ").append(roleForm(r, u));
                sb.append(" ").append(userForm(r, "/admin/delete", u.name(), "Delete", "sm red", null));
            }
            sb.append("</td></tr>");
        }
        sb.append("</table></div><p class='muted'>Resetting a password creates a temporary one that is shown once. The user must choose a new password when they sign in.</p>");
        sb.append("<div class='card'><h2>E-mail for reset links</h2><p>").append(esc(mailer.describe())).append("</p>");
        if (mailer.configured()) sb.append("<form method='post' action='/admin/testmail'>").append(csrf(r)).append("<button type='submit'>Send a test e-mail to ").append(me.email().isEmpty() ? "my address (add one under Account first)" : esc(me.email())).append("</button></form>");
        else sb.append("<p class='muted'>Create <b>smtp.properties</b> in the data folder (see the README) and restart the app.</p>");
        sb.append("</div>");
        send(r, 200, layout(r, "Users", sb.toString()));
    }
    private String userForm(Req r, String action, String name, String label, String cls, String ignored) {
        return "<form method='post' action='" + action + "' style='display:inline'>" + csrf(r) + "<input type='hidden' name='username' value='" + esc(name) + "'><button class='" + cls + "' type='submit'>" + esc(label) + "</button></form>";
    }
    private String roleForm(Req r, Auth.User u) {
        return "<form method='post' action='/admin/role' style='display:inline'>" + csrf(r) + "<input type='hidden' name='username' value='" + esc(u.name()) + "'><input type='hidden' name='role' value='"
            + (u.admin() ? "user" : "admin") + "'><button class='sm' type='submit'>" + (u.admin() ? "Make user" : "Make admin") + "</button></form>";
    }
    private void adminReset(Req r, Auth.User me) throws IOException {
        String temp = auth.adminReset(r.f("username"));
        if (temp == null) { back(r, "/admin/users", "No such user.", true); return; }
        log(r, "ADMIN_RESET", r.f("username"), "temporary password issued");
        usersPage(r, me, "<div class='card'><h2>Temporary password for " + esc(r.f("username")) + "</h2><p class='temp'>" + esc(temp)
            + "</p><p class='muted'>Give this to the user now. It is not shown again. They will be asked to choose a new password when they sign in.</p></div>");
    }
    private void testMail(Req r, Auth.User me) throws IOException {
        if (!mailer.configured()) { back(r, "/admin/users", "E-mail is not configured: " + mailer.problem(), true); return; }
        if (me.email().isEmpty()) { back(r, "/admin/users", "Add your own e-mail address under Account first.", true); return; }
        try {
            mailer.send(me.email(), "Twellium tracker test e-mail", "This is a test message from the Twellium tracker. E-mail is working.\r\n");
            log(r, "EMAIL_TEST", me.name(), "sent");
            back(r, "/admin/users", "Test e-mail sent to " + me.email() + ".", false);
        } catch (Exception e) {
            log(r, "EMAIL_TEST", me.name(), "failed: " + e.getMessage());
            back(r, "/admin/users", "Could not send: " + e.getMessage(), true);
        }
    }
    private void adminDelete(Req r, Auth.User me) throws IOException {
        String e = auth.delete(r.f("username"), me.name());
        log(r, "USER_DELETE", r.f("username"), e == null ? "deleted" : "refused: " + e);
        back(r, "/admin/users", e == null ? "User deleted." : e, e != null);
    }
    private void adminRole(Req r, Auth.User me) throws IOException {
        String role = r.f("role");
        if (!role.equals("admin") && !role.equals("user")) { back(r, "/admin/users", "Invalid role.", true); return; }
        if (r.f("username").equalsIgnoreCase(me.name())) { back(r, "/admin/users", "You cannot change your own role.", true); return; }
        auth.setRole(r.f("username"), role);
        log(r, "ROLE_CHANGE", r.f("username"), "now " + role);
        back(r, "/admin/users", "Role updated.", false);
    }

    // =====================================================================
    //  Tracker pages
    // =====================================================================
    private static String cls(boolean paid) { return paid ? "ok" : "bad"; }

    private void dashboard(Req r) throws IOException {
        List<Job> jobs = store.jobs();
        int invoiced = 0, open = 0;
        BigDecimal gross = Store.ZERO, adv = Store.ZERO, bal = Store.ZERO;
        StringBuilder attention = new StringBuilder();
        for (Job j : jobs) {
            Totals t = store.totals(j);
            if ("Invoiced".equals(j.status())) invoiced++; else open++;
            gross = gross.add(t.gross()); adv = adv.add(t.advance()); bal = bal.add(t.balance());
            if ("Open".equals(j.status()) && j.advance().signum() > 0) {
                List<String> missing = new ArrayList<>();
                for (String need : new String[]{"Customs Duty", "Shipping Line", "Terminal"}) {
                    boolean has = store.charges(j.ref()).stream().anyMatch(c -> c.type().equals(need) && "Paid".equals(c.status()) && c.amount().signum() > 0);
                    if (!has) missing.add(need);
                }
                if (!missing.isEmpty()) attention.append("<tr><td><a href='/job?ref=").append(enc(j.ref())).append("'>").append(esc(j.ref())).append("</a></td><td>").append(esc(j.bl()))
                    .append("</td><td class='n'>").append(money(j.advance())).append("</td><td>").append(esc(String.join(", ", missing))).append("</td></tr>");
            }
        }
        BigDecimal inv = Store.ZERO, rec = Store.ZERO;
        for (Tran t : store.trans()) { inv = inv.add(t.debit()); rec = rec.add(t.credit()); }
        StringBuilder sb = new StringBuilder(head("Dashboard", "Jobs, invoicing and payments at a glance", "")).append("<div data-live='dash'><div class='grid'>");
        sb.append(kpi("Jobs", String.valueOf(jobs.size()), "jobs", "")).append(kpi("Invoiced", String.valueOf(invoiced), "status", "green")).append(kpi("Open", String.valueOf(open), "clock", "amber"))
          .append(kpi("Gross payable (captured)", money(gross), "file", "")).append(kpi("Advances on sheets", money(adv), "cash", "")).append(kpi("Sheet balance", money(bal), "scale", "amber"))
          .append(kpi("Statement: invoiced", money(inv), "statement", "")).append(kpi("Statement: received", money(rec), "cash", "green")).append(kpi("Statement net (invoiced - received)", money(inv.subtract(rec)), "trend", "")).append("</div>");
        // charts
        Map<String, BigDecimal[]> months = new TreeMap<>();
        for (Tran t : store.trans()) {
            String m = t.date().length() >= 7 ? t.date().substring(0, 7) : "n/a";
            BigDecimal[] v = months.computeIfAbsent(m, k -> new BigDecimal[]{Store.ZERO, Store.ZERO});
            v[0] = v[0].add(t.debit()); v[1] = v[1].add(t.credit());
        }
        List<String> ml = new ArrayList<>(); List<BigDecimal> mi = new ArrayList<>(), mr = new ArrayList<>();
        for (var e : months.entrySet()) {
            String lab = e.getKey();
            try { lab = java.time.YearMonth.parse(e.getKey()).format(java.time.format.DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)); } catch (Exception ignored) { }
            ml.add(lab); mi.add(e.getValue()[0]); mr.add(e.getValue()[1]);
        }
        List<String> tl = new ArrayList<>(); List<Integer> ti = new ArrayList<>(), to = new ArrayList<>();
        for (String ty : new String[]{"BSW", "TW", "PI", "SK"}) {
            int a = 0, b = 0;
            for (Job j : jobs) if (j.type().equals(ty)) { if ("Invoiced".equals(j.status())) a++; else b++; }
            if (a + b > 0) { tl.add(ty); ti.add(a); to.add(b); }
        }
        List<Job> byBal = new ArrayList<>(jobs);
        byBal.sort((x, y) -> store.totals(y).balance().abs().compareTo(store.totals(x).balance().abs()));
        List<String> bl = new ArrayList<>(); List<BigDecimal> bv = new ArrayList<>();
        for (Job j : byBal.subList(0, Math.min(8, byBal.size()))) { BigDecimal b = store.totals(j).balance(); if (b.signum() != 0) { bl.add(j.ref()); bv.add(b); } }
        sb.append("<div class='charts'><div class='card'><h2>Statement by month</h2>").append(Charts.grouped("Invoiced and received by month", ml, mi, mr, "Invoiced", "Received")).append("</div>")
          .append("<div class='card'><h2>Jobs by type</h2>").append(Charts.stacked("Invoiced and open jobs by type", tl, ti, to, "Invoiced", "Open")).append("</div>")
          .append("<div class='card'><h2>Largest sheet balances</h2>").append(Charts.hbars("Largest job balances", bl, bv)).append("<p class='muted'>Blue: still to collect. Orange: advance held above the charges captured.</p></div></div>");
        sb.append("<div class='card'><h2>Needs attention</h2><p class='muted'>Open jobs where an advance has been paid but duty, shipping line or terminal is not captured yet.</p>");
        if (attention.length() == 0) sb.append("<p>Nothing outstanding.</p>");
        else sb.append("<div class='scroll'><table><tr><th>Job</th><th>BL</th><th class='n'>Advance</th><th>Not captured</th></tr>").append(attention).append("</table></div>");
        send(r, 200, layout(r, "Dashboard", sb.append("</div></div>").toString()));
    }
    private String stat(String label, String value) { return "<div class='stat'><span>" + esc(label) + "</span><b>" + esc(value) + "</b></div>"; }
    private String kpi(String label, String value, String icon, String tone) {
        return "<div class='stat has-ico'><div class='ico " + tone + "'>" + icon(icon) + "</div><div><span>" + esc(label) + "</span><b>" + esc(value) + "</b></div></div>";
    }

    private void jobsPage(Req r) throws IOException {
        String q = r.q("q").trim().toLowerCase(), st = r.q("status"), ty = r.q("type");
        StringBuilder sb = new StringBuilder(head("Jobs", "Search by BL, job, invoice number or goods", "<a class='btn' href='/job/new'>" + icon("plus") + "New job</a><a class='btn ghost' href='/export/jobs.csv'>" + icon("download") + "Export CSV</a>")).append("<div class='card'><form method='get' action='/jobs'><div class='row'><div><label>Search BL, job, invoice or goods</label><input name='q' value='")
            .append(esc(r.q("q"))).append("'></div><div><label>Status</label><select name='status'><option value=''>All</option>").append(opt("Open", st)).append(opt("Invoiced", st))
            .append("</select></div><div><label>Type</label><select name='type'><option value=''>All</option>");
        for (String t : new String[]{"BSW", "TW", "PI", "SK"}) sb.append(opt(t, ty));
        sb.append("</select></div><div><button type='submit'>Search</button></div></div></form></div>");
        sb.append("<div data-live='jobs'><div class='card scroll'><table><tr><th>Job</th><th>BL</th><th>Goods</th><th class='n'>Cont.</th><th>Status</th><th>Invoice</th><th class='n'>Gross payable</th><th class='n'>Advance</th><th class='n'>Balance</th></tr>");
        int n = 0;
        for (Job j : store.jobs()) {
            if (!st.isEmpty() && !j.status().equals(st)) continue;
            if (!ty.isEmpty() && !j.type().equals(ty)) continue;
            if (!q.isEmpty() && !(j.ref() + " " + j.bl() + " " + j.invoiceNo() + " " + j.goods() + " " + j.order()).toLowerCase().contains(q)) continue;
            Totals t = store.totals(j); n++;
            sb.append("<tr><td><a href='/job?ref=").append(enc(j.ref())).append("'>").append(esc(j.ref())).append("</a></td><td>").append(esc(j.bl())).append("</td><td>").append(esc(j.goods()))
              .append("</td><td class='n'>").append(j.containers()).append(" ").append(esc(j.size())).append("</td><td><span class='badge ").append(cls("Invoiced".equals(j.status()))).append("'>").append(esc(j.status()))
              .append("</span></td><td class='nw'>").append(esc(j.invoiceNo())).append(j.invoiceDate().isEmpty() ? "" : "<br><span class='muted'>" + date(j.invoiceDate()) + "</span>")
              .append("</td><td class='n'>").append(money(t.gross())).append("</td><td class='n'>").append(money(t.advance())).append("</td><td class='n'>").append(money(t.balance())).append("</td></tr>");
        }
        if (n == 0) sb.append("<tr><td colspan='9'>No jobs match.</td></tr>");
        send(r, 200, layout(r, "Jobs", sb.append("</table></div></div>").toString()));
    }

    private Job requireJob(Req r, String ref) throws IOException {
        Optional<Job> j = store.job(ref);
        if (j.isEmpty()) send(r, 404, layout(r, "Not found", "<div class='card'><h1>Job not found</h1><p><a href='/jobs'>Back to jobs</a></p></div>"));
        return j.orElse(null);
    }

    private void jobPage(Req r) throws IOException {
        Job j = requireJob(r, r.q("ref")); if (j == null) return;
        Totals t = store.totals(j);
        String ref = esc(j.ref());
        StringBuilder sb = new StringBuilder("<div class='crumb'><a href='/jobs'>Jobs</a> / ").append(ref).append("</div>")
            .append("<div data-live='job-head'>").append(head(ref + " <span class='badge " + cls("Invoiced".equals(j.status())) + "'>" + esc(j.status()) + "</span>", esc(j.goods()) + (j.bl().isEmpty() ? "" : " &middot; BL " + esc(j.bl())), ""))
            .append(j.updatedBy().isEmpty() ? "" : "<p class='muted' style='margin:-12px 0 16px'>Last saved by " + esc(j.updatedBy()) + " at " + esc(stamp(j.updatedAt())) + " UTC &middot; version " + j.version() + "</p>").append("</div>");
        // details form
        sb.append("<div data-live='job-form'><div class='card'><h2>Job details</h2><form method='post' action='/job/update'>").append(csrf(r)).append("<input type='hidden' name='ref' value='").append(ref).append("'><input type='hidden' name='version' value='").append(j.version()).append("'><div class='row'>")
          .append(field("BL", "<input name='bl' maxlength='30' value='" + esc(j.bl()) + "'>"))
          .append(field("Goods", "<input name='goods' maxlength='200' value='" + esc(j.goods()) + "'>"))
          .append(field("Containers", "<input name='containers' type='number' min='0' max='999' value='" + j.containers() + "' style='width:90px'>"))
          .append(field("Size", "<input name='size' maxlength='10' value='" + esc(j.size()) + "' style='width:90px'>"))
          .append(field("Status", "<select name='status'>" + opt("Open", j.status()) + opt("Invoiced", j.status()) + "</select>"))
          .append(field("Invoice no.", "<input name='invoiceNo' maxlength='20' value='" + esc(j.invoiceNo()) + "'>"))
          .append(field("Invoice date", "<input name='invoiceDate' type='date' value='" + esc(j.invoiceDate()) + "'>"))
          .append(field("Advance (sheet)", "<input class='amt' name='advance' value='" + j.advance().toPlainString() + "'>"))
          .append(field("On statement", "<select name='onStatement'><option value='0'" + (j.onStatement() ? "" : " selected") + ">No</option><option value='1'" + (j.onStatement() ? " selected" : "") + ">Yes</option></select>"))
          .append("</div><label>Notes</label><textarea name='notes' rows='2' maxlength='1000' style='width:100%'>").append(esc(j.notes())).append("</textarea>")
          .append("<p class='muted'>Order ").append(esc(j.order())).append(" &middot; Source: ").append(esc(j.source())).append("</p><button type='submit'>Save details</button></form></div></div>");
        // totals
        sb.append("<div data-live='job-totals'><div class='grid'>").append(stat("Charges captured", money(t.captured()))).append(stat("Taxable (service + haulage)", money(t.taxable()))).append(stat("Levies 5%", money(t.levies())))
          .append(stat("VAT 15%", money(t.vat()))).append(stat("Gross payable", money(t.gross()))).append(stat("Advance", money(t.advance()))).append(stat("Balance", money(t.balance())))
          .append(stat("Proforma lines not captured", money(t.notCaptured()))).append(stat("Statement invoiced / received", money(t.invoiced()) + " / " + money(t.received()))).append("</div></div>");
        // charges
        sb.append("<div data-live='job-charges'><div class='card'><h2>Charges</h2><div class='scroll'><table><tr><th>Charge</th><th>Source</th><th>Taxable</th><th class='n'>Amount</th><th>Status</th><th></th></tr>");
        StringBuilder forms = new StringBuilder();
        for (Charge c : store.charges(j.ref())) {
            String fid = "cf" + c.id();
            forms.append("<form id='").append(fid).append("' method='post' action='/charge/update'>").append(csrf(r)).append("<input type='hidden' name='id' value='").append(c.id()).append("'><input type='hidden' name='ref' value='").append(ref).append("'><input type='hidden' name='version' value='").append(c.version()).append("'></form>");
            forms.append("<form id='df").append(c.id()).append("' method='post' action='/charge/delete'>").append(csrf(r)).append("<input type='hidden' name='id' value='").append(c.id()).append("'><input type='hidden' name='ref' value='").append(ref).append("'><input type='hidden' name='version' value='").append(c.version()).append("'></form>");
            sb.append("<tr><td>").append(esc(c.type())).append("</td><td>").append(esc(c.source())).append("</td><td>").append(c.taxable() ? "Yes" : "").append("</td><td class='n'><input class='amt' form='").append(fid)
              .append("' name='amount' value='").append(c.amount().toPlainString()).append("'></td><td><select class='sm' form='").append(fid).append("' name='status'>").append(opt("Paid", c.status())).append(opt("Unpaid", c.status()))
              .append("</select></td><td><button class='sm' form='").append(fid).append("' type='submit'>Save</button> <button class='sm red' form='df").append(c.id()).append("' type='submit'>Delete</button></td></tr>");
        }
        sb.append("</table></div>").append(forms).append("<h2 style='margin-top:14px'>Add a charge</h2><form method='post' action='/charge/add'>").append(csrf(r)).append("<input type='hidden' name='ref' value='").append(ref).append("'><div class='row'>");
        StringBuilder types = new StringBuilder();
        for (CType ct : store.types()) types.append(opt(ct.name(), ""));
        StringBuilder srcs = new StringBuilder();
        for (String s : SOURCES) srcs.append(opt(s, ""));
        sb.append(field("Charge", "<select name='type'>" + types + "</select>")).append(field("Amount", "<input class='amt' name='amount' required>"))
          .append(field("Taxable", "<select name='taxable'><option value='0'>No</option><option value='1'>Yes</option></select>")).append(field("Source", "<select name='source'>" + srcs + "</select>"))
          .append(field("Status", "<select name='status'>" + opt("Paid", "") + opt("Unpaid", "") + "</select>")).append("<div><button type='submit'>Add charge</button></div></div></form></div></div>");
        // statement lines
        sb.append("<div data-live='job-trans'><div class='card'><h2>Statement lines for this job</h2>").append(tranTable(r, store.trans(j.ref()), false)).append(tranForm(r, j.ref(), j.bl())).append("</div></div>");
        List<Audit.Entry> hist = audit.forTarget(j.ref());
        sb.append("<div data-live='job-history'><div class='card'><h2>History</h2>");
        if (hist.isEmpty()) sb.append("<p class='muted'>No changes recorded in the tracker yet.</p>");
        else {
            sb.append("<div class='scroll'><table><tr><th>When (UTC)</th><th>User</th><th>Action</th><th>Details</th></tr>");
            for (Audit.Entry e : hist.subList(0, Math.min(hist.size(), 15))) sb.append("<tr><td class='mono'>").append(esc(stamp(e.time()))).append("</td><td>").append(esc(e.user())).append("</td><td>").append(esc(e.action())).append("</td><td>").append(esc(e.details())).append("</td></tr>");
            sb.append("</table></div>");
        }
        sb.append("</div></div>");
        send(r, 200, layout(r, j.ref(), sb.toString()));
    }
    /** Someone else saved the same record first: nothing is overwritten; tell the user who/when. */
    private void clash(Req r, String path, String what, String target, String by, String at) throws IOException {
        String who = by == null || by.isEmpty() ? "Someone else" : by;
        log(r, "EDIT_CONFLICT", target, "tried to save a " + what + " that " + who + " changed first");
        back(r, path, who + " changed this " + what + (at == null || at.isEmpty() ? "" : " (" + stamp(at) + " UTC)") + " while you were editing. Your change was NOT saved. The latest values are shown below - please check them and re-apply your change if it is still needed.", true);
    }
    private void clashCharge(Req r, String ref) throws IOException {
        Audit.Entry e = audit.forTarget(ref).stream().filter(x -> x.action().startsWith("CHARGE_")).findFirst().orElse(null);
        clash(r, "/job?ref=" + enc(ref), "charge", ref, e == null ? "" : e.user(), e == null ? "" : e.time());
    }
    private static String stamp(String iso) { return iso == null || iso.length() < 19 ? "" : iso.substring(0, 19).replace('T', ' '); }
    private String field(String label, String input) { return "<div><label>" + esc(label) + "</label>" + input + "</div>"; }

    private static BigDecimal amount(String s) {
        try {
            BigDecimal b = new BigDecimal(s.trim().replace(",", ""));
            if (b.signum() < 0 || b.compareTo(new BigDecimal("1000000000")) > 0) throw new IllegalArgumentException();
            return b.setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (RuntimeException e) { throw new IllegalArgumentException("Enter an amount of 0 or more, for example 1250.50."); }
    }
    private static String dateOrEmpty(String s) {
        if (s == null || s.isBlank()) return "";
        try { return LocalDate.parse(s.trim()).toString(); } catch (Exception e) { throw new IllegalArgumentException("Enter the date as yyyy-mm-dd."); }
    }
    private static int intIn(String s, int lo, int hi) {
        try { int v = Integer.parseInt(s.trim()); if (v < lo || v > hi) throw new NumberFormatException(); return v; }
        catch (NumberFormatException e) { throw new IllegalArgumentException("Enter a whole number between " + lo + " and " + hi + "."); }
    }

    private void updateJob(Req r) throws IOException {
        Job j = requireJob(r, r.f("ref")); if (j == null) return;
        String ref = enc(j.ref());
        try {
            String status = r.f("status");
            if (!status.equals("Open") && !status.equals("Invoiced")) throw new IllegalArgumentException("Choose a valid status.");
            Job nj = new Job(j.ref(), j.type(), j.order(), cap(r.f("bl"), 30), cap(r.f("goods"), 200), intIn(r.f("containers"), 0, 999), cap(r.f("size"), 10), status,
                cap(r.f("invoiceNo"), 20), dateOrEmpty(r.f("invoiceDate")), r.f("onStatement").equals("1"), amount(r.f("advance")), j.source(), cap(r.raw("notes").trim(), 1000), j.version(), "", "");
            if (!store.updateJob(nj, intIn(r.f("version"), 1, Integer.MAX_VALUE), r.session.user)) { clash(r, "/job?ref=" + ref, "job", j.ref(), j.updatedBy(), j.updatedAt()); return; }
            log(r, "JOB_UPDATE", j.ref(), diff(j, nj));
            notify(r, "job", j.ref(), "updated the job details");
            back(r, "/job?ref=" + ref, "Job saved.", false);
        } catch (IllegalArgumentException e) { back(r, "/job?ref=" + ref, e.getMessage(), true); }
    }
    private static void chg(List<String> d, String name, Object a, Object b) { if (!String.valueOf(a).equals(String.valueOf(b))) d.add(name + ": " + a + " -> " + b); }
    private static String diff(Job a, Job b) {
        List<String> d = new ArrayList<>();
        chg(d, "BL", a.bl(), b.bl()); chg(d, "goods", a.goods(), b.goods()); chg(d, "containers", a.containers(), b.containers()); chg(d, "size", a.size(), b.size());
        chg(d, "status", a.status(), b.status()); chg(d, "invoice no", a.invoiceNo(), b.invoiceNo()); chg(d, "invoice date", a.invoiceDate(), b.invoiceDate());
        chg(d, "on statement", a.onStatement(), b.onStatement()); chg(d, "advance", a.advance().toPlainString(), b.advance().toPlainString()); chg(d, "notes", a.notes(), b.notes());
        return d.isEmpty() ? "no changes" : String.join("; ", d);
    }
    private static String cap(String s, int n) { s = s.replace("\r", " ").replace("\n", " "); return s.length() > n ? s.substring(0, n) : s; }

    private void addCharge(Req r) throws IOException {
        Job j = requireJob(r, r.f("ref")); if (j == null) return;
        String ref = enc(j.ref());
        try {
            String type = r.f("type"), src = r.f("source"), status = r.f("status");
            if (store.types().stream().noneMatch(t -> t.name().equals(type))) throw new IllegalArgumentException("Choose a charge type.");
            if (!Arrays.asList(SOURCES).contains(src)) throw new IllegalArgumentException("Choose a source.");
            if (!status.equals("Paid") && !status.equals("Unpaid")) throw new IllegalArgumentException("Choose Paid or Unpaid.");
            BigDecimal amt = amount(r.f("amount"));
            store.addCharge(j.ref(), type, amt, r.f("taxable").equals("1"), src, status);
            log(r, "CHARGE_ADD", j.ref(), type + " " + amt.toPlainString() + " (" + status + ", " + src + ")");
            notify(r, "charge", j.ref(), "added a " + type + " charge");
            back(r, "/job?ref=" + ref, "Charge added.", false);
        } catch (IllegalArgumentException e) { back(r, "/job?ref=" + ref, e.getMessage(), true); }
    }
    private void updateCharge(Req r) throws IOException {
        String ref = enc(r.f("ref"));
        try {
            int id = intIn(r.f("id"), 1, Integer.MAX_VALUE);
            Optional<Charge> c = store.charge(id);
            String status = r.f("status");
            if (c.isEmpty() || !c.get().jobRef().equals(r.f("ref"))) throw new IllegalArgumentException("Charge not found.");
            if (!status.equals("Paid") && !status.equals("Unpaid")) throw new IllegalArgumentException("Choose Paid or Unpaid.");
            BigDecimal na = amount(r.f("amount"));
            if (!store.updateCharge(id, na, status, intIn(r.f("version"), 1, Integer.MAX_VALUE))) { clashCharge(r, r.f("ref")); return; }
            log(r, "CHARGE_UPDATE", r.f("ref"), c.get().type() + ": amount " + c.get().amount().toPlainString() + " -> " + na.toPlainString() + "; status " + c.get().status() + " -> " + status);
            notify(r, "charge", r.f("ref"), "updated the " + c.get().type() + " charge");
            back(r, "/job?ref=" + ref, "Charge saved.", false);
        } catch (IllegalArgumentException e) { back(r, "/job?ref=" + ref, e.getMessage(), true); }
    }
    private void deleteCharge(Req r) throws IOException {
        String ref = enc(r.f("ref"));
        try {
            int id = intIn(r.f("id"), 1, Integer.MAX_VALUE);
            Optional<Charge> c = store.charge(id);
            if (c.isEmpty() || !c.get().jobRef().equals(r.f("ref"))) throw new IllegalArgumentException("Charge not found.");
            if (!store.deleteCharge(id, intIn(r.f("version"), 1, Integer.MAX_VALUE))) { clashCharge(r, r.f("ref")); return; }
            log(r, "CHARGE_DELETE", r.f("ref"), c.get().type() + " " + c.get().amount().toPlainString() + " (" + c.get().status() + ")");
            notify(r, "charge", r.f("ref"), "deleted the " + c.get().type() + " charge");
            back(r, "/job?ref=" + ref, "Charge deleted.", false);
        } catch (IllegalArgumentException e) { back(r, "/job?ref=" + ref, e.getMessage(), true); }
    }

    private void newJobPage(Req r, String error) throws IOException {
        send(r, 200, layout(r, "New job", head("New job", "Add the job, then enter its charges", "") + err(error) + "<div class='card'><form method='post' action='/job/new'>" + csrf(r) + "<div class='row'>"
            + field("Job ref (e.g. BSW170)", "<input name='ref' maxlength='15' required value='" + esc(r.f("ref")) + "'>") + field("Order no.", "<input name='order' maxlength='20' value='" + esc(r.f("order")) + "'>")
            + field("BL", "<input name='bl' maxlength='30' value='" + esc(r.f("bl")) + "'>") + field("Goods", "<input name='goods' maxlength='200' value='" + esc(r.f("goods")) + "'>")
            + field("Containers", "<input name='containers' type='number' min='0' max='999' value='" + (r.f("containers").isEmpty() ? "1" : esc(r.f("containers"))) + "' style='width:90px'>")
            + field("Size", "<input name='size' maxlength='10' placeholder='20ft / 40ft' value='" + esc(r.f("size")) + "' style='width:100px'>")
            + "<div><button type='submit'>Create job</button></div></div></form></div>"));
    }
    private void createJob(Req r) throws IOException {
        try {
            String ref = r.f("ref").toUpperCase();
            if (!ref.matches("[A-Z0-9/_-]{2,15}")) throw new IllegalArgumentException("Job ref must be 2-15 letters, numbers, / _ or -.");
            String type = ref.startsWith("BSW") ? "BSW" : ref.startsWith("TW") ? "TW" : ref.startsWith("PI") ? "PI" : ref.startsWith("SK") ? "SK" : "OTHER";
            Job j = new Job(ref, type, cap(r.f("order"), 20), cap(r.f("bl"), 30), cap(r.f("goods"), 200), intIn(r.f("containers"), 0, 999), cap(r.f("size"), 10), "Open", "", "", false, Store.ZERO, "Manual", "", 1, "", "");
            if (!store.addJob(j, r.session.user)) throw new IllegalArgumentException("A job with that reference already exists.");
            log(r, "JOB_CREATE", ref, "BL " + j.bl() + "; " + j.containers() + " x " + j.size());
            notify(r, "job", ref, "created the job");
            back(r, "/job?ref=" + enc(ref), "Job created. Add its charges below.", false);
        } catch (IllegalArgumentException e) { newJobPage(r, e.getMessage()); }
    }

    private void statusPage(Req r) throws IOException {
        List<CType> tracked = store.types().stream().filter(CType::tracked).toList();
        StringBuilder sb = new StringBuilder(head("Charge status", "Green: an amount is captured. Red: not captured yet.", "") + "<div data-live='status'><div class='card scroll'><table><tr><th>Job</th><th>BL</th>");
        for (CType t : tracked) sb.append("<th class='n'>").append(esc(t.name())).append("</th>");
        sb.append("<th class='n'>Gross</th><th class='n'>Balance</th></tr>");
        for (Job j : store.jobs()) {
            List<Charge> cs = store.charges(j.ref());
            sb.append("<tr><td><a href='/job?ref=").append(enc(j.ref())).append("'>").append(esc(j.ref())).append("</a></td><td>").append(esc(j.bl())).append("</td>");
            for (CType t : tracked) {
                BigDecimal sum = Store.ZERO;
                for (Charge c : cs) if (c.type().equals(t.name()) && "Paid".equals(c.status())) sum = sum.add(c.amount());
                boolean paid = sum.signum() > 0;
                sb.append("<td class='").append(cls(paid)).append("'>").append(paid ? money(sum) : "Unpaid").append("</td>");
            }
            Totals tot = store.totals(j);
            sb.append("<td class='n'>").append(money(tot.gross())).append("</td><td class='n'>").append(money(tot.balance())).append("</td></tr>");
        }
        send(r, 200, layout(r, "Charge status", sb.append("</table></div></div>").toString()));
    }

    private String tranTable(Req r, List<Tran> list, boolean showJob) {
        List<Tran> l = new ArrayList<>(list);
        l.sort(Comparator.comparing(Tran::date).thenComparingInt(Tran::id));
        BigDecimal d = Store.ZERO, c = Store.ZERO;
        StringBuilder sb = new StringBuilder("<div class='scroll'><table><tr><th>Date</th><th>Type</th><th>Reference</th>").append(showJob ? "<th>Job</th>" : "").append("<th>BL</th><th class='n'>Invoiced</th><th class='n'>Received</th><th>Source</th><th></th></tr>");
        for (Tran t : l) {
            d = d.add(t.debit()); c = c.add(t.credit());
            sb.append("<tr><td>").append(date(t.date())).append("</td><td>").append(esc(t.type())).append("</td><td>").append(esc(t.ref())).append("</td>");
            if (showJob) sb.append("<td>").append(t.jobRef().isEmpty() ? "" : "<a href='/job?ref=" + enc(t.jobRef()) + "'>" + esc(t.jobRef()) + "</a>").append("</td>");
            sb.append("<td>").append(esc(t.bl())).append("</td><td class='n'>").append(t.debit().signum() == 0 ? "" : money(t.debit())).append("</td><td class='n'>").append(t.credit().signum() == 0 ? "" : money(t.credit()))
              .append("</td><td class='muted'>").append(esc(t.source())).append("</td><td><form method='post' action='/tran/delete'>").append(csrf(r)).append("<input type='hidden' name='id' value='").append(t.id())
              .append("'><input type='hidden' name='back' value='").append(esc(t.jobRef())).append("'><button class='sm red' type='submit'>Delete</button></form></td></tr>");
        }
        sb.append("<tr class='tot'><td colspan='").append(showJob ? 5 : 4).append("'>Totals (net ").append(money(d.subtract(c))).append(")</td><td class='n'>").append(money(d)).append("</td><td class='n'>").append(money(c)).append("</td><td colspan='2'></td></tr></table></div>");
        return sb.toString();
    }
    private String tranForm(Req r, String ref, String bl) {
        return "<h2 style='margin-top:14px'>Add a statement line</h2><form method='post' action='/tran/add'>" + csrf(r) + "<input type='hidden' name='ref' value='" + esc(ref) + "'><div class='row'>"
            + field("Date", "<input type='date' name='date' value='" + LocalDate.now() + "' required>")
            + field("Type", "<select name='type'>" + opt("TRANSFER", "") + opt("INVOICE", "") + opt("REFUND", "") + opt("OTHER", "") + "</select>")
            + field("Reference", "<input name='reference' maxlength='40'>") + field("BL", "<input name='bl' maxlength='30' value='" + esc(bl) + "'>")
            + field("Invoiced (debit)", "<input class='amt' name='debit' value='0'>") + field("Received (credit)", "<input class='amt' name='credit' value='0'>")
            + "<div><button type='submit'>Add line</button></div></div></form>";
    }
    private void statementPage(Req r) throws IOException {
        String job = r.q("job");
        List<Tran> list = job.isEmpty() ? store.trans() : store.trans(job);
        StringBuilder jobs = new StringBuilder("<option value=''>All jobs</option>");
        for (Job j : store.jobs()) jobs.append(opt(j.ref(), job));
        send(r, 200, layout(r, "Statement", head("Statement and payments", "Invoices raised and money received from Twellium", "") + "<div class='card'><form method='get' action='/statement'><div class='row'><div><label>Job</label><select name='job'>" + jobs
            + "</select></div><div><button type='submit'>Filter</button></div></div></form></div><div data-live='stmt'><div class='card'>" + tranTable(r, list, true) + (job.isEmpty() ? tranForm(r, "", "") : tranForm(r, job, store.job(job).map(Job::bl).orElse(""))) + "</div></div>"));
    }
    private void addTran(Req r) throws IOException {
        String ref = r.f("ref");
        try {
            String type = r.f("type");
            if (!Set.of("TRANSFER", "INVOICE", "REFUND", "OTHER").contains(type)) throw new IllegalArgumentException("Choose a type.");
            if (!ref.isEmpty() && store.job(ref).isEmpty()) throw new IllegalArgumentException("Job not found.");
            String d = dateOrEmpty(r.f("date"));
            if (d.isEmpty()) throw new IllegalArgumentException("Enter a date.");
            BigDecimal deb = amount(r.f("debit")), cred = amount(r.f("credit"));
            store.addTran(new Tran(0, d, type, cap(r.f("reference"), 40), cap(r.f("bl"), 30), ref, deb, cred, "Added in tracker"));
            log(r, "TRAN_ADD", ref.isEmpty() ? "-" : ref, type + " " + d + " invoiced " + deb.toPlainString() + " received " + cred.toPlainString());
            notify(r, "tran", ref, "added a statement line");
            back(r, ref.isEmpty() ? "/statement" : "/job?ref=" + enc(ref), "Statement line added.", false);
        } catch (IllegalArgumentException e) { back(r, ref.isEmpty() ? "/statement" : "/job?ref=" + enc(ref), e.getMessage(), true); }
    }
    private void deleteTran(Req r) throws IOException {
        String back = r.f("back");
        try {
            int tid = intIn(r.f("id"), 1, Integer.MAX_VALUE);
            store.trans().stream().filter(t -> t.id() == tid).findFirst().ifPresent(t ->
                log(r, "TRAN_DELETE", t.jobRef().isEmpty() ? "-" : t.jobRef(), t.type() + " " + t.date() + " " + t.ref() + " invoiced " + t.debit().toPlainString() + " received " + t.credit().toPlainString()));
            boolean gone = store.deleteTran(tid);
            if (gone) notify(r, "tran", back, "removed a statement line");
            back(r, back.isEmpty() ? "/statement" : "/job?ref=" + enc(back), gone ? "Statement line deleted." : "That statement line was already removed.", !gone); }
        catch (IllegalArgumentException e) { back(r, "/statement", e.getMessage(), true); }
    }

    private void ratesPage(Req r) throws IOException {
        StringBuilder sb = new StringBuilder(head("Rate sheet", "Standard charges by number of containers", "") + "<div class='card scroll'><table><tr><th>Containers</th><th>Size</th><th>Item</th><th class='n'>Rate</th><th>Basis</th></tr>");
        for (Rate x : store.rates()) sb.append("<tr><td>").append(esc(x.band())).append("</td><td>").append(esc(x.size())).append("</td><td>").append(esc(x.item())).append("</td><td class='n'>").append(money(x.rate())).append("</td><td>").append(esc(x.basis())).append("</td></tr>");
        send(r, 200, layout(r, "Rates", sb.append("</table></div>").toString()));
    }



    // =====================================================================
    //  Backups (administrators)
    // =====================================================================
    private void backupPage(Req r) throws IOException {
        StringBuilder sb = new StringBuilder(head("Backups", "Safe copies of the database, kept outside the app", "<a class='btn ghost' href='/admin/backup/download'>" + icon("download") + "Download a copy now</a>"));
        sb.append("<div class='card'><h2>Automatic backups</h2>");
        if (backup.configured()) {
            sb.append("<p>Folder: <b class='mono'>").append(esc(backup.folder())).append("</b><br>Every day at ").append(esc(backup.time())).append(", keeping the newest ").append(backup.keep()).append(" copies.</p>")
              .append("<div class='msg ").append(backup.lastOk() ? "good" : "err").append("'>").append(icon(backup.lastOk() ? "status" : "alert")).append("<div>").append(esc(backup.status())).append("</div></div>")
              .append("<form method='post' action='/admin/backup/run'>").append(csrf(r)).append("<button type='submit'>").append(icon("download")).append("Back up now</button></form>");
        } else {
            sb.append("<p>Not set up yet. Copy <b>backup.properties.example</b> into the data folder as <b>backup.properties</b>, set <b>folder</b> to a folder inside your Google Drive (Google Drive for desktop), and restart the app.</p>");
        }
        sb.append("</div>");
        List<Backup.Info> files = backup.files();
        if (!files.isEmpty()) {
            sb.append("<div class='card scroll'><table><tr><th>Backup file</th><th class='n'>Size</th><th>Saved (UTC)</th></tr>");
            for (Backup.Info f : files) sb.append("<tr><td class='mono'>").append(esc(f.name())).append("</td><td class='n'>").append(f.size() / 1024).append(" KB</td><td class='mono'>").append(esc(stamp(f.modified()))).append("</td></tr>");
            sb.append("</table></div>");
        }
        sb.append("<div class='card'><h2>Restoring a copy</h2><p class='muted'>Stop the app, copy the chosen backup file over <b>twellium.db</b> in the data folder (delete twellium.db-wal and twellium.db-shm if present), then start the app again. Backups hold the database only; the mail password in smtp.properties is deliberately not copied.</p></div>");
        send(r, 200, layout(r, "Backups", sb.toString()));
    }
    private void runBackup(Req r, Auth.User me) throws IOException {
        String e = backup.run(me.name());
        back(r, "/admin/backup", e == null ? "Backup saved." : "Backup failed: " + e, e != null);
    }
    private void downloadBackup(Req r, Auth.User me) throws IOException {
        java.nio.file.Path t = backup.temporaryCopy();
        try {
            byte[] b = java.nio.file.Files.readAllBytes(t);
            log(r, "BACKUP_DOWNLOAD", "twellium.db", (b.length / 1024) + " KB");
            sendBytes(r, 200, "application/octet-stream", b, "attachment; filename=\"twellium-backup-" + LocalDate.now() + ".db\"");
        } finally { java.nio.file.Files.deleteIfExists(t); }
    }

    private void auditPage(Req r) throws IOException {
        String fu = r.q("user").trim().toLowerCase(), fa = r.q("action"), fq = r.q("q").trim().toLowerCase(), from = r.q("from"), to = r.q("to");
        List<Audit.Entry> all = audit.all();
        Set<String> actions = new TreeSet<>();
        for (Audit.Entry e : all) actions.add(e.action());
        List<Audit.Entry> rows = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0; i--) {
            Audit.Entry e = all.get(i);
            if (!fu.isEmpty() && !e.user().toLowerCase().contains(fu)) continue;
            if (!fa.isEmpty() && !e.action().equals(fa)) continue;
            if (!fq.isEmpty() && !(e.target() + " " + e.details()).toLowerCase().contains(fq)) continue;
            String day = e.time().length() >= 10 ? e.time().substring(0, 10) : "";
            if (!from.isEmpty() && day.compareTo(from) < 0) continue;
            if (!to.isEmpty() && day.compareTo(to) > 0) continue;
            rows.add(e);
        }
        String bad = audit.verify();
        StringBuilder sb = new StringBuilder(head("Audit trail", "Who did what, and when. Edits or removals are detected.", ""));
        sb.append(bad == null ? "<div class='chain msg good'>Integrity check passed: " + all.size() + " entries, none altered or removed.</div>" : "<div class='chain msg err'>Integrity check FAILED: " + esc(bad) + "</div>");
        sb.append("<div class='card'><form method='get' action='/audit'><div class='row'><div><label>User</label><input name='user' value='").append(esc(r.q("user"))).append("'></div><div><label>Action</label><select name='action'><option value=''>All</option>");
        for (String a : actions) sb.append(opt(a, fa));
        sb.append("</select></div><div><label>From</label><input type='date' name='from' value='").append(esc(from)).append("'></div><div><label>To</label><input type='date' name='to' value='").append(esc(to))
          .append("'></div><div><label>Contains</label><input name='q' value='").append(esc(r.q("q"))).append("'></div><div><button type='submit'>Filter</button> <a class='btn' href='/audit.csv'>Download CSV</a></div></div></form></div>");
        sb.append("<div class='card scroll'><p class='muted'>Showing ").append(Math.min(rows.size(), 300)).append(" of ").append(rows.size()).append(" matching entries, newest first. Times are UTC.</p><table><tr><th>#</th><th>When (UTC)</th><th>User</th><th>IP</th><th>Action</th><th>Target</th><th>Details</th></tr>");
        for (Audit.Entry e : rows.subList(0, Math.min(rows.size(), 300)))
            sb.append("<tr><td>").append(e.id()).append("</td><td class='mono'>").append(esc(stamp(e.time()))).append("</td><td>").append(esc(e.user())).append("</td><td class='mono'>").append(esc(e.ip())).append("</td><td>")
              .append(esc(e.action())).append("</td><td>").append(esc(e.target())).append("</td><td>").append(esc(e.details())).append("</td></tr>");
        send(r, 200, layout(r, "Audit trail", sb.append("</table></div>").toString()));
    }
    private void auditCsv(Req r) throws IOException {
        log(r, "AUDIT_EXPORT", "audit.csv", "");
        StringBuilder sb = new StringBuilder(Csv.line("id", "time", "user", "ip", "action", "target", "details", "prev", "hash"));
        for (Audit.Entry e : audit.all()) sb.append(Csv.line(String.valueOf(e.id()), e.time(), safe(e.user()), e.ip(), e.action(), safe(e.target()), safe(e.details()), e.prev(), e.hash()));
        sendBytes(r, 200, "text/csv; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8), "attachment; filename=\"twellium_audit.csv\"");
    }

    private static String safe(String s) { return s != null && !s.isEmpty() && "=+-@".indexOf(s.charAt(0)) >= 0 ? "'" + s : s; }
    private void exportJobs(Req r) throws IOException {
        log(r, "EXPORT", "jobs.csv", "");
        StringBuilder sb = new StringBuilder(Csv.line("Job", "Type", "BL", "Goods", "Containers", "Size", "Status", "InvoiceNo", "InvoiceDate", "ChargesCaptured", "Taxable", "Levies", "VAT", "GrossPayable", "Advance", "Balance", "StatementInvoiced", "StatementReceived"));
        for (Job j : store.jobs()) {
            Totals t = store.totals(j);
            sb.append(Csv.line(j.ref(), j.type(), safe(j.bl()), safe(j.goods()), String.valueOf(j.containers()), j.size(), j.status(), j.invoiceNo(), j.invoiceDate(), t.captured().toPlainString(), t.taxable().toPlainString(),
                t.levies().toPlainString(), t.vat().toPlainString(), t.gross().toPlainString(), t.advance().toPlainString(), t.balance().toPlainString(), t.invoiced().toPlainString(), t.received().toPlainString()));
        }
        sendBytes(r, 200, "text/csv; charset=utf-8", sb.toString().getBytes(StandardCharsets.UTF_8), "attachment; filename=\"twellium_jobs.csv\"");
    }
}
