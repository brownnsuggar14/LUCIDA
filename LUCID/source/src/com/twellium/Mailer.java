package com.twellium;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Sends plain-text e-mail through an SMTP server (no outside libraries).
 * Settings live in data/smtp.properties: host, port, security (ssl | starttls | none), username, password, from, baseUrl.
 */
final class Mailer {
    record Config(String host, int port, String security, String user, String pass, String from, String baseUrl) {}
    private record Reply(int code, List<String> lines) {}

    private final Path file;
    private volatile Config cfg;
    private volatile String problem = "smtp.properties not found";

    Mailer(Path dir) { this.file = dir.resolve("smtp.properties"); reload(); }

    void reload() {
        cfg = null;
        if (!Files.exists(file)) { problem = "No smtp.properties file in the data folder."; return; }
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) { p.load(r); } catch (IOException e) { problem = "Could not read smtp.properties."; return; }
        String host = p.getProperty("host", "").trim(), from = p.getProperty("from", "").trim(), base = p.getProperty("baseUrl", "").trim();
        String sec = p.getProperty("security", "starttls").trim().toLowerCase();
        if (host.isEmpty() || from.isEmpty() || base.isEmpty()) { problem = "smtp.properties needs host, from and baseUrl."; return; }
        if (!sec.equals("ssl") && !sec.equals("starttls") && !sec.equals("none")) { problem = "security must be ssl, starttls or none."; return; }
        if (!base.startsWith("http://") && !base.startsWith("https://")) { problem = "baseUrl must start with http:// or https://"; return; }
        int port;
        try { port = Integer.parseInt(p.getProperty("port", sec.equals("ssl") ? "465" : sec.equals("starttls") ? "587" : "25").trim()); }
        catch (NumberFormatException e) { problem = "port must be a number."; return; }
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (from.contains("\r") || from.contains("\n")) { problem = "Invalid from address."; return; }
        cfg = new Config(host, port, sec, p.getProperty("username", "").trim(), p.getProperty("password", ""), from, base);
        problem = null;
    }

    boolean configured() { return cfg != null; }
    String problem() { return problem; }
    String baseUrl() { return cfg == null ? "" : cfg.baseUrl(); }
    String describe() { Config c = cfg; return c == null ? "Not configured: " + problem : c.host() + ":" + c.port() + " (" + c.security() + "), from " + c.from(); }

    private static String clean(String s) {
        if (s == null || s.indexOf('\r') >= 0 || s.indexOf('\n') >= 0) throw new IllegalArgumentException("Invalid header value");
        return s;
    }

    void send(String to, String subject, String body) throws IOException {
        Config c = cfg;
        if (c == null) throw new IOException("E-mail is not configured.");
        clean(to); clean(subject);
        Socket sock = open(c);
        try {
            sock.setSoTimeout(20_000);
            BufferedReader in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            OutputStream out = sock.getOutputStream();
            expect(read(in), 220);
            Reply caps = ehlo(in, out);
            if (c.security().equals("starttls")) {
                write(out, "STARTTLS"); expect(read(in), 220);
                sock = tls(sock, c);
                sock.setSoTimeout(20_000);
                in = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                out = sock.getOutputStream();
                caps = ehlo(in, out);
            }
            if (!c.user().isEmpty()) {
                boolean plain = caps.lines().stream().anyMatch(l -> l.toUpperCase().contains("PLAIN"));
                if (plain || caps.lines().stream().noneMatch(l -> l.toUpperCase().contains("LOGIN"))) {
                    String cred = Base64.getEncoder().encodeToString(("\0" + c.user() + "\0" + c.pass()).getBytes(StandardCharsets.UTF_8));
                    write(out, "AUTH PLAIN " + cred); expect(read(in), 235);
                } else {
                    write(out, "AUTH LOGIN"); expect(read(in), 334);
                    write(out, Base64.getEncoder().encodeToString(c.user().getBytes(StandardCharsets.UTF_8))); expect(read(in), 334);
                    write(out, Base64.getEncoder().encodeToString(c.pass().getBytes(StandardCharsets.UTF_8))); expect(read(in), 235);
                }
            }
            write(out, "MAIL FROM:<" + addr(c.from()) + ">"); expect(read(in), 250);
            write(out, "RCPT TO:<" + addr(to) + ">"); expect(read(in), 250, 251);
            write(out, "DATA"); expect(read(in), 354);
            String msg = "From: " + c.from() + "\r\nTo: " + to + "\r\nSubject: =?UTF-8?B?" + Base64.getEncoder().encodeToString(subject.getBytes(StandardCharsets.UTF_8)) + "?=\r\n"
                + "Date: " + ZonedDateTime.now().format(DateTimeFormatter.RFC_1123_DATE_TIME) + "\r\nMessage-ID: <" + UUID.randomUUID() + "@twellium>\r\nMIME-Version: 1.0\r\n"
                + "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n";
            String b64 = Base64.getMimeEncoder(76, "\r\n".getBytes()).encodeToString(body.getBytes(StandardCharsets.UTF_8));
            out.write((msg + b64 + "\r\n.\r\n").getBytes(StandardCharsets.UTF_8)); out.flush();
            expect(read(in), 250);
            write(out, "QUIT");
        } finally { try { sock.close(); } catch (IOException ignored) { } }
    }

    private static String addr(String a) {
        int lt = a.indexOf('<'), gt = a.indexOf('>');
        return lt >= 0 && gt > lt ? a.substring(lt + 1, gt) : a;
    }
    private Socket open(Config c) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(c.host(), c.port()), 15_000);
        return c.security().equals("ssl") ? tls(s, c) : s;
    }
    private static Socket tls(Socket plain, Config c) throws IOException {
        SSLSocket ss = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(plain, c.host(), c.port(), true);
        SSLParameters p = ss.getSSLParameters();
        p.setEndpointIdentificationAlgorithm("HTTPS");     // verify the server certificate matches the host name
        ss.setSSLParameters(p);
        ss.startHandshake();
        return ss;
    }
    private static Reply ehlo(BufferedReader in, OutputStream out) throws IOException {
        write(out, "EHLO twellium.local");
        Reply r = read(in); expect(r, 250); return r;
    }
    private static void write(OutputStream out, String line) throws IOException { out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8)); out.flush(); }
    private static Reply read(BufferedReader in) throws IOException {
        List<String> lines = new ArrayList<>(); int code = 0;
        while (true) {
            String l = in.readLine();
            if (l == null) throw new IOException("The mail server closed the connection.");
            if (l.length() < 3) throw new IOException("Unexpected reply from the mail server.");
            try { code = Integer.parseInt(l.substring(0, 3)); } catch (NumberFormatException e) { throw new IOException("Unexpected reply from the mail server."); }
            lines.add(l.length() > 4 ? l.substring(4) : "");
            if (l.length() == 3 || l.charAt(3) == ' ') return new Reply(code, lines);
        }
    }
    private static void expect(Reply r, int... ok) throws IOException {
        for (int c : ok) if (r.code() == c) return;
        throw new IOException("The mail server replied " + r.code() + ": " + String.join(" ", r.lines()));
    }
}
