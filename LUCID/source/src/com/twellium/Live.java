package com.twellium;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Pushes "something changed" notices to every open page (Server-Sent Events). No data values are sent, only who did what to which job. */
final class Live {
    private static final int MAX_TOTAL = 200, MAX_PER_USER = 12;
    private static final String EVICT = new String("evict");   // compared by identity: tells an old connection to step aside
    private static final class Client {
        final String user; final long created = System.nanoTime(); final LinkedBlockingQueue<String> q = new LinkedBlockingQueue<>(200);
        Client(String user) { this.user = user; }
    }
    private final Set<Client> clients = ConcurrentHashMap.newKeySet();

    static String json(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n', '\r', '\t' -> sb.append(' ');
                default -> { if (c < 0x20) sb.append(' '); else sb.append(c); }
            }
        }
        return sb.toString();
    }

    void publish(String type, String ref, String by, String text) {
        String msg = "{\"type\":\"" + json(type) + "\",\"ref\":\"" + json(ref) + "\",\"by\":\"" + json(by) + "\",\"text\":\"" + json(text) + "\"}";
        for (Client c : clients) c.q.offer(msg);          // a slow or stuck browser never blocks anyone
    }
    int count() { return clients.size(); }

    /** Holds the connection open and streams events until the browser leaves or the session ends. The caller has set the security headers. */
    void stream(HttpExchange ex, Auth auth, String sid, String user) throws IOException {
        // Every page load opens a new connection and the server only notices a closed one at its next write.
        // So when a user already has MAX_PER_USER, the oldest ones are asked to step aside instead of refusing the newest.
        java.util.List<Client> mine = new java.util.ArrayList<>();
        for (Client k : clients) if (k.user.equalsIgnoreCase(user)) mine.add(k);
        mine.sort(java.util.Comparator.comparingLong(k -> k.created));
        while (mine.size() >= MAX_PER_USER) mine.remove(0).q.offer(EVICT);
        if (clients.size() >= MAX_TOTAL) { ex.sendResponseHeaders(429, -1); return; }
        Client c = new Client(user);
        clients.add(c);
        try {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Accel-Buffering", "no");
            ex.sendResponseHeaders(200, 0);
            OutputStream out = ex.getResponseBody();
            out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8)); out.flush();
            while (true) {
                String msg = c.q.poll(8, TimeUnit.SECONDS);
                if (msg == EVICT) break;
                if (msg == null) {
                    if (auth.session(sid, false) == null) { out.write("event: bye\ndata: {}\n\n".getBytes(StandardCharsets.UTF_8)); out.flush(); break; }
                    out.write(": keep-alive\n\n".getBytes(StandardCharsets.UTF_8)); out.flush();
                } else { out.write(("data: " + msg + "\n\n").getBytes(StandardCharsets.UTF_8)); out.flush(); }
            }
        } catch (IOException | InterruptedException e) { /* the browser went away */ }
        finally { clients.remove(c); }
    }
}
