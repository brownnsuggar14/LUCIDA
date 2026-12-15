package com.twellium;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Helpers shared by the page code: escaping, number/date formatting, icons and the style sheet. */
final class Html {
    private Html() {}

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    static String money(BigDecimal b) {
        if (b == null) return "";
        return new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)).format(b);
    }

    static String date(String iso) {
        if (iso == null || iso.isBlank()) return "";
        try { return LocalDate.parse(iso).format(DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.ENGLISH)); }
        catch (Exception e) { return esc(iso); }
    }

    static String opt(String value, String current) {
        return "<option value=\"" + esc(value) + "\"" + (value.equals(current) ? " selected" : "") + ">" + esc(value) + "</option>";
    }

    static String initials(String name) {
        if (name == null || name.isBlank()) return "?";
        String[] parts = name.trim().split("[._\\- ]+");
        String a = parts[0].substring(0, 1);
        String b = parts.length > 1 && !parts[1].isEmpty() ? parts[1].substring(0, 1) : (parts[0].length() > 1 ? parts[0].substring(1, 2) : "");
        return (a + b).toUpperCase(Locale.ROOT);
    }

    /** Small line icons (24x24, they take the surrounding text colour). */
    static String icon(String name) {
        String p = switch (name) {
            case "dashboard", "dash" -> "<rect x='3' y='3' width='7' height='9' rx='1.5'/><rect x='14' y='3' width='7' height='5' rx='1.5'/><rect x='14' y='12' width='7' height='9' rx='1.5'/><rect x='3' y='16' width='7' height='5' rx='1.5'/>";
            case "jobs" -> "<rect x='3' y='7' width='18' height='13' rx='2'/><path d='M9 7V5a2 2 0 0 1 2-2h2a2 2 0 0 1 2 2v2M3 13h18'/>";
            case "status", "check" -> "<circle cx='12' cy='12' r='9'/><path d='M8 12l3 3 5-6'/>";
            case "statement" -> "<path d='M6 3h12v18l-3-2-3 2-3-2-3 2z'/><path d='M9 8h6M9 12h6'/>";
            case "rates" -> "<path d='M19 5L5 19'/><circle cx='7' cy='7' r='2.5'/><circle cx='17' cy='17' r='2.5'/>";
            case "users" -> "<circle cx='9' cy='8' r='3.5'/><path d='M2.5 20a6.5 6.5 0 0 1 13 0'/><path d='M16 4.5a3.5 3.5 0 0 1 0 7M18 20a6.5 6.5 0 0 0-3-5.5'/>";
            case "audit" -> "<path d='M12 3l8 3v6c0 5-3.5 8-8 9-4.5-1-8-4-8-9V6z'/><path d='M9 12l2 2 4-4'/>";
            case "account" -> "<circle cx='12' cy='12' r='9'/><circle cx='12' cy='10' r='3'/><path d='M6.5 18a6 6 0 0 1 11 0'/>";
            case "logout" -> "<path d='M9 4H5a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h4'/><path d='M16 17l5-5-5-5M21 12H9'/>";
            case "plus" -> "<path d='M12 5v14M5 12h14'/>";
            case "download" -> "<path d='M12 4v11M7 11l5 5 5-5M5 20h14'/>";
            case "clock" -> "<circle cx='12' cy='12' r='9'/><path d='M12 7v5l3 2'/>";
            case "cash" -> "<rect x='2' y='6' width='20' height='12' rx='2'/><circle cx='12' cy='12' r='2.5'/>";
            case "file" -> "<path d='M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z'/><path d='M14 3v5h5M9 13h6M9 17h6'/>";
            case "scale" -> "<path d='M12 3v18M6 21h12M5 7h14'/><path d='M5 7l-3 7a3.5 3.5 0 0 0 6 0zM19 7l-3 7a3.5 3.5 0 0 0 6 0z'/>";
            case "trend", "chart" -> "<path d='M3 17l6-6 4 4 8-8'/><path d='M15 7h6v6'/>";
            case "alert" -> "<path d='M12 3l10 18H2z'/><path d='M12 10v5M12 18h.01'/>";
            case "mail" -> "<rect x='3' y='5' width='18' height='14' rx='2'/><path d='M3 7l9 6 9-6'/>";
            default -> "<circle cx='12' cy='12' r='9'/>";
        };
        return "<svg class='ic' viewBox='0 0 24 24' fill='none' stroke='currentColor' stroke-width='1.8' stroke-linecap='round' stroke-linejoin='round' aria-hidden='true'>" + p + "</svg>";
    }

    static final String CSS = """
        :root{--accent:#2563eb;--bg:#f2f4f8;--panel:#fff;--ink:#101828;--muted:#667085;--line:#e4e7ec;--soft:#f8fafc;--navy:#0b1f3f;--navy2:#123062;--field:#cfd5e1;
          --link:#1d4ed8;--ok:#067647;--okbg:#dcfae6;--bad:#b42318;--badbg:#fee4e2;--warn:#b54708;--warnbg:#fef0c7;--tint:#e8f0ff;
          --c1:#2e75b6;--c2:#4caf6d;--c3:#d4574e;--c4:#ee8434;--shadow:0 1px 2px rgba(16,24,40,.05),0 2px 8px rgba(16,24,40,.06);--r:12px}
        @media (prefers-color-scheme:dark){:root{--bg:#0a1120;--panel:#111b30;--ink:#e8edf7;--muted:#9aa8c2;--line:#233253;--soft:#0e1729;--field:#2e3f66;--link:#8ab4ff;--tint:#16284d;
          --ok:#6ee7a8;--okbg:#0f3d2b;--bad:#fda29b;--badbg:#4a1b17;--warn:#fec84b;--warnbg:#4a3412;--shadow:0 1px 2px rgba(0,0,0,.4),0 2px 10px rgba(0,0,0,.35)}}
        input[type=hidden]{display:none!important}
        *{box-sizing:border-box}html{-webkit-text-size-adjust:100%;scroll-behavior:smooth}
        body{margin:0;font:14.5px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Inter,Roboto,"Helvetica Neue",Arial,sans-serif;color:var(--ink);background:var(--bg);font-variant-numeric:tabular-nums}
        a{color:var(--link);text-decoration:none}a:hover{text-decoration:underline}.ic{width:18px;height:18px;flex:none}
        .skip{position:absolute;left:-999px;top:8px;background:var(--panel);color:var(--ink);padding:8px 14px;border-radius:8px;z-index:99;box-shadow:var(--shadow)}.skip:focus{left:8px}
        /* ---------- app shell ---------- */
        .app{display:grid;grid-template-columns:252px minmax(0,1fr);min-height:100vh}
        .side{background:linear-gradient(185deg,var(--navy) 0%,var(--navy2) 100%);color:#c9d6ef;padding:20px 14px 16px;display:flex;flex-direction:column;gap:4px;position:sticky;top:0;height:100vh;overflow-y:auto}
        .brand{display:flex;align-items:center;gap:12px;padding:2px 8px 20px;color:#fff}.brand b{display:block;font-size:16px;letter-spacing:.2px;line-height:1.2}.brand small{display:block;font-size:11.5px;color:#9db3dd;margin-top:2px}
        .logo{width:38px;height:38px;border-radius:11px;background:linear-gradient(135deg,#6d9bff,var(--accent));color:#fff;display:flex;align-items:center;justify-content:center;font-weight:800;font-size:18px;flex:none;box-shadow:0 4px 12px rgba(0,0,0,.25)}
        .side nav{display:flex;flex-direction:column;gap:2px}.side h6{margin:16px 12px 6px;font-size:10.5px;letter-spacing:.13em;text-transform:uppercase;color:#7f95c2;font-weight:700}.side h6:first-child{margin-top:4px}
        .side nav a{display:flex;align-items:center;gap:11px;padding:9px 12px;border-radius:9px;color:#c9d6ef;font-weight:500}
        .side nav a:hover{background:rgba(255,255,255,.08);color:#fff;text-decoration:none}.side nav a.on{background:rgba(255,255,255,.15);color:#fff;box-shadow:inset 3px 0 0 #8fb4ff}
        .me{margin-top:auto;border-top:1px solid rgba(255,255,255,.12);padding:14px 6px 2px;display:flex;align-items:center;gap:10px}
        .avatar{width:36px;height:36px;border-radius:50%;background:linear-gradient(135deg,#6d9bff,var(--accent));color:#fff;display:flex;align-items:center;justify-content:center;font-weight:700;font-size:13px;flex:none}
        .who{flex:1;min-width:0;line-height:1.25}.who b{display:block;color:#fff;font-size:13px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.who a{font-size:11.5px;color:#9db3dd;text-transform:capitalize}
        .me form{margin:0}.iconbtn{background:rgba(255,255,255,.1)!important;padding:8px!important;border-radius:9px;display:flex;box-shadow:none!important;color:#dbe6ff!important}.iconbtn:hover{background:rgba(255,255,255,.22)!important}
        .content{min-width:0;display:flex;flex-direction:column}main{padding:30px 36px 10px;max-width:1340px;width:100%;margin:0 auto;flex:1}
        .foot{padding:18px 36px 26px;color:var(--muted);font-size:12px;display:flex;justify-content:space-between;flex-wrap:wrap;gap:6px}
        /* ---------- page header ---------- */
        .head{display:flex;flex-wrap:wrap;align-items:flex-end;justify-content:space-between;gap:12px;margin:0 0 22px}
        .head h1,main>h1{font-size:26px;font-weight:700;letter-spacing:-.018em;margin:0;color:var(--ink);display:flex;align-items:center;gap:12px;flex-wrap:wrap}.head .sub{color:var(--muted);margin:4px 0 0;font-size:13.5px}
        .actions{display:flex;gap:8px;flex-wrap:wrap}.crumb{font-size:12.5px;color:var(--muted);margin-bottom:8px}
        h2{font-size:15px;font-weight:650;margin:0 0 12px;color:var(--ink)}
        /* ---------- cards and tiles ---------- */
        .card{background:var(--panel);border:1px solid var(--line);border-radius:var(--r);padding:20px;margin-bottom:18px;box-shadow:var(--shadow)}
        .grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(215px,1fr));gap:14px;margin-bottom:18px}
        .stat{background:var(--panel);border:1px solid var(--line);border-radius:var(--r);padding:15px 18px;box-shadow:var(--shadow)}
        .stat span{display:block;color:var(--muted);font-size:12.5px;font-weight:500}.stat b{display:block;font-size:19px;font-weight:700;margin-top:3px;letter-spacing:-.01em;color:var(--ink)}
        .stat.has-ico{display:flex;gap:14px;align-items:center}.stat.has-ico b{font-size:21px}
        .ico{width:44px;height:44px;border-radius:12px;background:var(--tint);color:var(--link);display:flex;align-items:center;justify-content:center;flex:none}
        .ico.green{background:var(--okbg);color:var(--ok)}.ico.red{background:var(--badbg);color:var(--bad)}.ico.amber{background:var(--warnbg);color:var(--warn)}
        .charts{display:grid;grid-template-columns:repeat(auto-fit,minmax(310px,1fr));gap:16px;margin-bottom:18px}.charts .card{margin:0}
        svg.chart{width:100%;height:auto;display:block}.c1{fill:var(--c1)}.c2{fill:var(--c2)}.c3{fill:var(--c3)}.c4{fill:var(--c4)}.gl{stroke:var(--line);stroke-width:1}
        .axis{font:11px -apple-system,"Segoe UI",Arial,sans-serif;fill:var(--muted)}.in{font:600 11px -apple-system,"Segoe UI",Arial,sans-serif;fill:#fff}
        /* ---------- tables ---------- */
        .scroll{overflow-x:auto}.card.scroll{padding:0}.card.scroll>p{padding:14px 18px 0;margin:0}.card>.scroll{border:1px solid var(--line);border-radius:10px}
        table{border-collapse:separate;border-spacing:0;width:100%;background:var(--panel)}
        th{background:var(--soft);color:var(--muted);text-align:left;padding:11px 14px;font-size:11.5px;font-weight:650;letter-spacing:.05em;text-transform:uppercase;white-space:nowrap;border-bottom:1px solid var(--line)}
        td{padding:11px 14px;border-bottom:1px solid var(--line);vertical-align:middle}tr:last-child td{border-bottom:0}table tr:hover td{background:var(--soft)}
        td.n,th.n,td.nw{white-space:nowrap}td.n,th.n{text-align:right}tr.tot td{background:var(--soft);font-weight:700;border-top:2px solid var(--line)}
        td.ok,td.bad{text-align:center;font-weight:600;font-size:13px;white-space:nowrap}td.ok,table tr:hover td.ok{background:var(--okbg);color:var(--ok)}td.bad,table tr:hover td.bad{background:var(--badbg);color:var(--bad)}
        .badge{display:inline-flex;align-items:center;gap:6px;padding:3px 11px;border-radius:999px;font-size:12px;font-weight:650;vertical-align:middle}.badge:before{content:'';width:7px;height:7px;border-radius:50%;background:currentColor}
        .badge.ok{background:var(--okbg);color:var(--ok)}.badge.bad{background:var(--badbg);color:var(--bad)}.badge.warn{background:var(--warnbg);color:var(--warn)}
        /* ---------- forms and buttons ---------- */
        label{display:block;font-size:12px;font-weight:600;color:var(--muted);margin:10px 0 5px}
        input,select,textarea{font:inherit;color:var(--ink);background:var(--panel);padding:8px 11px;border:1px solid var(--field);border-radius:9px;max-width:100%;min-height:38px;transition:border-color .15s,box-shadow .15s}
        input:focus,select:focus,textarea:focus{outline:none;border-color:var(--accent);box-shadow:0 0 0 3px rgba(37,99,235,.22)}input[type=checkbox]{width:auto;min-height:0}
        input.amt{width:130px;text-align:right}select.sm,td input.amt{min-height:32px;padding:4px 9px}textarea{min-height:64px}
        .row{display:flex;flex-wrap:wrap;gap:6px 16px;align-items:flex-end}.row>div{min-width:150px}
        button,.btn{background:var(--accent);color:#fff;border:0;border-radius:9px;padding:9px 18px;cursor:pointer;font:inherit;font-weight:600;text-decoration:none;display:inline-flex;align-items:center;gap:7px;box-shadow:0 1px 2px rgba(16,24,40,.14);transition:filter .15s,transform .05s}
        button:hover,.btn:hover{filter:brightness(.9);text-decoration:none;color:#fff}button:active,.btn:active{transform:translateY(1px)}
        button:focus-visible,.btn:focus-visible,a:focus-visible{outline:3px solid rgba(37,99,235,.45);outline-offset:2px}
        .btn.ghost{background:var(--panel);color:var(--ink);border:1px solid var(--field);box-shadow:none}.btn.ghost:hover{background:var(--soft);color:var(--ink);filter:none}
        button.sm{padding:5px 12px;font-size:12.5px;border-radius:8px}button.red{background:#d92d20}button.link{background:none;color:#fff;padding:0;box-shadow:none;text-decoration:underline}
        .msg{display:flex;gap:10px;align-items:flex-start;padding:12px 16px;border-radius:10px;margin-bottom:16px;font-weight:500}.msg.good{background:var(--okbg);color:var(--ok)}.msg.err{background:var(--badbg);color:var(--bad)}
        .muted{color:var(--muted);font-size:12.5px}.mono{font-family:ui-monospace,Consolas,"SF Mono",monospace;font-size:12px}.chain{margin-bottom:16px}
        .temp{font-family:ui-monospace,Consolas,monospace;font-size:20px;letter-spacing:.04em;background:var(--warnbg);color:var(--warn);padding:8px 14px;border-radius:9px;display:inline-block;border:1px dashed currentColor}
        .live{width:9px;height:9px;border-radius:50%;background:#7f95c2;display:inline-block;flex:none}.live.on{background:#4ade80;box-shadow:0 0 0 3px rgba(74,222,128,.25)}
        .toasts{position:fixed;right:16px;bottom:16px;display:flex;flex-direction:column;gap:8px;z-index:90;max-width:320px}
        .toast{background:var(--navy);color:#fff;padding:10px 14px;border-radius:10px;box-shadow:0 6px 20px rgba(0,0,0,.25);font-size:13px;transition:opacity .4s}.toast.out{opacity:0}
        .livebanner{position:fixed;left:50%;top:12px;transform:translateX(-50%);background:var(--warnbg);color:var(--warn);padding:10px 18px;border-radius:10px;box-shadow:var(--shadow);z-index:95;font-weight:600}.livebanner a{margin-left:8px}
        .flash{animation:flash 1.6s ease}@keyframes flash{from{background:rgba(250,204,21,.30)}to{background:transparent}}
        /* ---------- sign-in screens ---------- */
        .authwrap{display:grid;grid-template-columns:minmax(0,1.05fr) minmax(0,.95fr);min-height:100vh}
        .hero{background:radial-gradient(circle at 12% 15%,rgba(79,140,255,.40),transparent 45%),radial-gradient(circle at 90% 85%,rgba(76,175,109,.28),transparent 42%),linear-gradient(160deg,var(--navy),var(--navy2));color:#dbe6ff;padding:48px 58px;display:flex;flex-direction:column;justify-content:space-between;gap:26px}
        .hero .brand{padding:0}.hero h2{font-size:36px;line-height:1.14;letter-spacing:-.022em;color:#fff;margin:0 0 14px;max-width:470px}.hero p{color:#b9caeb;font-size:15px;max-width:470px;margin:0 0 26px}
        .hero ul{list-style:none;margin:0;padding:0;display:grid;gap:16px;max-width:470px}.hero li{display:flex;gap:14px;align-items:flex-start}
        .hero li i{width:40px;height:40px;border-radius:11px;background:rgba(255,255,255,.12);display:flex;align-items:center;justify-content:center;color:#d6e4ff;flex:none}
        .hero li b{display:block;color:#fff;font-size:14.5px}.hero li span{color:#aebfe3;font-size:13px}.hero small{color:#8da6d8;font-size:12px}
        .authpane{display:flex;align-items:center;justify-content:center;padding:34px 20px;background:var(--bg)}.authpane>div{width:100%;max-width:420px}
        .auth{width:100%;padding:32px 32px 28px}.auth h1{font-size:23px;margin:0 0 4px;color:var(--ink)}.auth p.lead{color:var(--muted);margin:0 0 6px}
        .auth input,.auth select{width:100%}.auth button{width:100%;margin-top:18px;justify-content:center;padding:11px}.links{text-align:center;margin-top:18px;font-size:13px;line-height:1.9}
        /* ---------- small screens and print ---------- */
        @media(max-width:980px){.app{grid-template-columns:1fr}.side{position:static;height:auto;flex-direction:row;flex-wrap:wrap;align-items:center;padding:10px 12px;gap:6px}
          .brand{padding:0 8px 0 4px}.brand small{display:none}.side nav{flex-direction:row;flex-wrap:wrap;flex:1;gap:2px}.side h6{display:none}.side nav a{padding:7px 10px}.me{margin:0;border:0;padding:0}
          main{padding:20px 14px 6px}.foot{padding:14px}.authwrap{grid-template-columns:1fr}.hero{padding:26px 22px;gap:12px}.hero h2{font-size:24px}.hero p,.hero ul,.hero small{display:none}}
        @media(max-width:560px){.row>div{min-width:120px;flex:1}.head h1{font-size:21px}}
        @media print{.side,.foot,button,.btn,.actions,.skip{display:none!important}.app{display:block}main{padding:0}.card,.stat{box-shadow:none}body{background:#fff}}
        """;
}
