package com.twellium;

import java.math.BigDecimal;
import java.util.List;

import static com.twellium.Html.esc;

/** Plain inline-SVG charts (no JavaScript needed). */
final class Charts {
    private Charts() {}

    private static String short_(BigDecimal v) {
        double d = v.doubleValue(), a = Math.abs(d);
        if (a >= 1_000_000) return String.format("%.1fM", d / 1_000_000);
        if (a >= 1_000) return String.format("%.0fk", d / 1_000);
        return String.format("%.0f", d);
    }

    /** Two bars per label, e.g. invoiced vs received per month. */
    static String grouped(String title, List<String> labels, List<BigDecimal> a, List<BigDecimal> b, String nameA, String nameB) {
        int n = labels.size(); int w = 460, h = 240, left = 48, bottom = 40, top = 16, plotH = h - bottom - top;
        double max = 1;
        for (int i = 0; i < n; i++) max = Math.max(max, Math.max(a.get(i).doubleValue(), b.get(i).doubleValue()));
        StringBuilder s = new StringBuilder(svgOpen(w, h, title));
        for (int g = 0; g <= 4; g++) {
            double y = top + plotH - plotH * g / 4.0;
            s.append("<line x1='").append(left).append("' y1='").append(y).append("' x2='").append(w - 8).append("' y2='").append(y).append("' class='gl' stroke='#e4e7ec'/>")
             .append("<text x='").append(left - 6).append("' y='").append(y + 4).append("' class='axis' font-size='11' fill='#667085' text-anchor='end'>").append(short_(BigDecimal.valueOf(max * g / 4))).append("</text>");
        }
        double slot = (w - left - 8.0) / Math.max(n, 1), bw = Math.min(40, slot / 3);
        for (int i = 0; i < n; i++) {
            double cx = left + slot * i + slot / 2;
            double ha = plotH * a.get(i).doubleValue() / max, hb = plotH * b.get(i).doubleValue() / max;
            s.append("<rect class='c1' fill='#2e75b6' rx='3' x='").append(cx - bw - 2).append("' y='").append(top + plotH - ha).append("' width='").append(bw).append("' height='").append(ha).append("'><title>").append(esc(nameA + " " + labels.get(i) + ": " + Html.money(a.get(i)))).append("</title></rect>")
             .append("<rect class='c2' fill='#4caf6d' rx='3' x='").append(cx + 2).append("' y='").append(top + plotH - hb).append("' width='").append(bw).append("' height='").append(hb).append("'><title>").append(esc(nameB + " " + labels.get(i) + ": " + Html.money(b.get(i)))).append("</title></rect>")
             .append("<text x='").append(cx).append("' y='").append(h - bottom + 16).append("' class='axis' font-size='11' fill='#667085' text-anchor='middle'>").append(esc(labels.get(i))).append("</text>");
        }
        s.append(legend(w, h, new String[]{nameA, nameB}, new String[]{"c1", "c2"}));
        return s.append("</svg>").toString();
    }

    /** Horizontal bars; positive values use class c1, negative values class c4. */
    static String hbars(String title, List<String> labels, List<BigDecimal> values) {
        int n = Math.max(labels.size(), 1); int w = 460, rowH = 26, h = 20 + rowH * n + 8, left = 80;
        double max = 1;
        for (BigDecimal v : values) max = Math.max(max, Math.abs(v.doubleValue()));
        StringBuilder s = new StringBuilder(svgOpen(w, h, title));
        for (int i = 0; i < labels.size(); i++) {
            double y = 14 + rowH * i, len = (w - left - 70) * Math.abs(values.get(i).doubleValue()) / max;
            s.append("<text x='").append(left - 6).append("' y='").append(y + 14).append("' class='axis' font-size='11' fill='#667085' text-anchor='end'>").append(esc(labels.get(i))).append("</text>")
             .append("<rect class='").append(values.get(i).signum() >= 0 ? "c1' fill='#2e75b6" : "c4' fill='#ee8434").append("' rx='3' x='").append(left).append("' y='").append(y).append("' width='").append(Math.max(len, 1)).append("' height='18'><title>")
             .append(esc(labels.get(i) + ": " + Html.money(values.get(i)))).append("</title></rect><text x='").append(left + len + 5).append("' y='").append(y + 14).append("' class='axis' font-size='11' fill='#667085'>").append(short_(values.get(i))).append("</text>");
        }
        return s.append("</svg>").toString();
    }

    /** Stacked horizontal bars of two counts per label. */
    static String stacked(String title, List<String> labels, List<Integer> a, List<Integer> b, String nameA, String nameB) {
        int n = Math.max(labels.size(), 1); int w = 460, rowH = 30, h = 20 + rowH * n + 34, left = 56;
        double max = 1;
        for (int i = 0; i < labels.size(); i++) max = Math.max(max, a.get(i) + b.get(i));
        StringBuilder s = new StringBuilder(svgOpen(w, h, title));
        for (int i = 0; i < labels.size(); i++) {
            double y = 12 + rowH * i, scale = (w - left - 40) / max, la = a.get(i) * scale, lb = b.get(i) * scale;
            s.append("<text x='").append(left - 6).append("' y='").append(y + 15).append("' class='axis' font-size='11' fill='#667085' text-anchor='end'>").append(esc(labels.get(i))).append("</text>");
            if (a.get(i) > 0) s.append("<rect class='c2' fill='#4caf6d' rx='3' x='").append(left).append("' y='").append(y).append("' width='").append(la).append("' height='20'><title>").append(esc(nameA + ": " + a.get(i))).append("</title></rect><text x='").append(left + la / 2).append("' y='").append(y + 14).append("' class='in' font-size='11' font-weight='bold' fill='#fff' text-anchor='middle'>").append(a.get(i)).append("</text>");
            if (b.get(i) > 0) s.append("<rect class='c3' fill='#d4574e' rx='3' x='").append(left + la).append("' y='").append(y).append("' width='").append(lb).append("' height='20'><title>").append(esc(nameB + ": " + b.get(i))).append("</title></rect><text x='").append(left + la + lb / 2).append("' y='").append(y + 14).append("' class='in' font-size='11' font-weight='bold' fill='#fff' text-anchor='middle'>").append(b.get(i)).append("</text>");
        }
        s.append(legend(w, h, new String[]{nameA, nameB}, new String[]{"c2", "c3"}));
        return s.append("</svg>").toString();
    }

    private static String svgOpen(int w, int h, String title) {
        return "<svg viewBox='0 0 " + w + " " + h + "' role='img' aria-label='" + esc(title) + "' class='chart'><title>" + esc(title) + "</title>";
    }
    private static String legend(int w, int h, String[] names, String[] cls) {
        StringBuilder s = new StringBuilder(); int x = 12;
        for (int i = 0; i < names.length; i++) {
            s.append("<rect class='").append(cls[i]).append("' x='").append(x).append("' y='").append(h - 16).append("' width='10' height='10'/><text x='").append(x + 14).append("' y='").append(h - 7).append("' class='axis' font-size='11' fill='#667085'>").append(esc(names[i])).append("</text>");
            x += 24 + names[i].length() * 6;
        }
        return s.toString();
    }
}
