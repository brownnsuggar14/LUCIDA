package com.twellium;

import java.util.ArrayList;
import java.util.List;

/** Minimal RFC-4180 CSV reader/writer. */
final class Csv {
    private Csv() {}

    static List<String[]> parse(String s) {
        List<String[]> rows = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        boolean q = false, any = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q) {
                if (c == '"') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '"') { sb.append('"'); i++; } else q = false;
                } else sb.append(c);
            } else if (c == '"') { q = true; any = true; }
            else if (c == ',') { cur.add(sb.toString()); sb.setLength(0); any = true; }
            else if (c == '\r') { /* ignore */ }
            else if (c == '\n') {
                if (any || sb.length() > 0 || !cur.isEmpty()) { cur.add(sb.toString()); rows.add(cur.toArray(new String[0])); }
                cur = new ArrayList<>(); sb.setLength(0); any = false;
            } else { sb.append(c); any = true; }
        }
        if (any || sb.length() > 0 || !cur.isEmpty()) { cur.add(sb.toString()); rows.add(cur.toArray(new String[0])); }
        return rows;
    }

    static String esc(String v) {
        if (v == null) return "";
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) return "\"" + v.replace("\"", "\"\"") + "\"";
        return v;
    }

    static String line(String... f) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < f.length; i++) { if (i > 0) sb.append(','); sb.append(esc(f[i])); }
        return sb.append("\r\n").toString();
    }
}
