package com.twellium;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;

/** Company name, tagline and accent colour. Optional file data/brand.properties: name, tagline, color (#rrggbb). */
final class Brand {
    final String name, tagline, color;

    Brand(Path dir) {
        String n = "Twellium Finance", t = "Job and finance tracker", c = "#2563eb";
        Path f = dir.resolve("brand.properties");
        if (Files.exists(f)) {
            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
                String pn = p.getProperty("name", "").trim(), pt = p.getProperty("tagline", "").trim(), pc = p.getProperty("color", "").trim();
                if (!pn.isEmpty() && pn.length() <= 40) n = pn;
                if (!pt.isEmpty() && pt.length() <= 80) t = pt;
                if (pc.matches("#[0-9a-fA-F]{6}")) c = pc;
            } catch (IOException ignored) { }
        }
        name = n; tagline = t; color = c;
    }
    String initial() {
        for (char c : name.toCharArray()) if (Character.isLetterOrDigit(c) && c < 128) return String.valueOf(Character.toUpperCase(c));
        return "T";
    }
}
