package com.twellium;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** First start: fill the database from the old CSV files (if present) or from the bundled starting data. */
final class Migrate {
    private Migrate() {}

    private static String get(String[] r, int i) { return i < r.length ? r[i] : ""; }
    private static String money(String s) { return (s == null || s.isBlank()) ? "0.00" : new BigDecimal(s.trim()).setScale(2, RoundingMode.HALF_UP).toPlainString(); }
    private static int bool(String s) { return "1".equals(s) || "true".equalsIgnoreCase(s) ? 1 : 0; }
    private static int integer(String s) { try { return Integer.parseInt(s.trim()); } catch (Exception e) { return 0; } }

    private static List<String[]> csv(Path dir, String name) throws IOException {
        Path p = dir.resolve(name);
        if (!Files.exists(p)) return null;
        List<String[]> rows = Csv.parse(Files.readString(p, StandardCharsets.UTF_8));
        return rows.isEmpty() ? new ArrayList<>() : rows.subList(1, rows.size());
    }
    private static List<String[]> seed(String name) throws IOException {
        try (InputStream in = Migrate.class.getResourceAsStream("/seed/" + name)) {
            if (in == null) throw new IOException("Missing starting data file " + name);
            List<String[]> rows = Csv.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return rows.subList(1, rows.size());
        }
    }

    /** Returns a short description of what was loaded. */
    static String run(Db db, Path dir) throws IOException {
        if (db.meta("loaded") != null) return null;
        boolean fromCsv = Files.exists(dir.resolve("jobs.csv"));
        String now = java.time.Instant.now().toString();
        db.tx(() -> {
            if (fromCsv) {
                for (String[] r : csv(dir, "jobs.csv")) db.update("INSERT INTO jobs(ref,type,order_no,bl,goods,containers,size,status,invoice_no,invoice_date,on_statement,advance,source,notes,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,'import',?)",
                    get(r,0), get(r,1), get(r,2), get(r,3), get(r,4), integer(get(r,5)), get(r,6), get(r,7), get(r,8), get(r,9), bool(get(r,10)), money(get(r,11)), get(r,12), get(r,13), now);
                List<String[]> ch = csv(dir, "charges.csv"); if (ch != null) for (String[] r : ch)
                    db.update("INSERT INTO charges(id,job_ref,type,amount,taxable,source,status) VALUES(?,?,?,?,?,?,?)", integer(get(r,0)), get(r,1), get(r,2), money(get(r,3)), bool(get(r,4)), get(r,5), get(r,6));
                List<String[]> tr = csv(dir, "trans.csv"); if (tr != null) for (String[] r : tr)
                    db.update("INSERT INTO trans(id,date,type,ref,bl,job_ref,debit,credit,source) VALUES(?,?,?,?,?,?,?,?,?)", integer(get(r,0)), get(r,1), get(r,2), get(r,3), get(r,4), get(r,5), money(get(r,6)), money(get(r,7)), get(r,8));
                List<String[]> ty = csv(dir, "types.csv"); if (ty != null) for (String[] r : ty)
                    db.update("INSERT INTO types(name,nature,tracked,sort_order) VALUES(?,?,?,?)", get(r,0), get(r,1), bool(get(r,2)), integer(get(r,3)));
                List<String[]> ra = csv(dir, "rates.csv"); if (ra != null) for (String[] r : ra)
                    db.update("INSERT INTO rates(band,size,item,rate,basis) VALUES(?,?,?,?,?)", get(r,0), get(r,1), get(r,2), money(get(r,3)), get(r,4));
                List<String[]> us = csv(dir, "users.csv"); if (us != null) for (String[] r : us) if (r.length >= 9)
                    db.update("INSERT INTO users(name,salt,hash,question,a_salt,a_hash,role,must_change,created,email) VALUES(?,?,?,?,?,?,?,?,?,?)", r[0], r[1], r[2], integer(r[3]), r[4], r[5], r[6], bool(r[7]), r[8], r.length > 9 ? r[9] : "");
                List<String[]> au = csv(dir, "audit.csv"); if (au != null) for (String[] r : au) if (r.length >= 9)
                    db.update("INSERT INTO audit(id,time,user,ip,action,target,details,prev,hash) VALUES(?,?,?,?,?,?,?,?,?)", Long.parseLong(r[0]), r[1], r[2], r[3], r[4], r[5], r[6], r[7], r[8]);
                List<String[]> rs = csv(dir, "resets.csv"); if (rs != null) for (String[] r : rs) if (r.length >= 3)
                    db.update("INSERT INTO resets(hash,user,expires) VALUES(?,?,?)", r[0], r[1], Long.parseLong(r[2]));
            } else {
                for (String[] r : seed("tblJobs.csv")) db.update("INSERT INTO jobs(ref,type,order_no,bl,goods,containers,size,status,invoice_no,invoice_date,on_statement,advance,source,notes,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,'',1,'',?)",
                    get(r,0), get(r,1), get(r,2), get(r,3), get(r,4), integer(get(r,5)), get(r,6), get(r,7), get(r,8), get(r,9), bool(get(r,10)), money(get(r,11)), get(r,12), now);
                for (String[] r : seed("tblCharges.csv")) db.update("INSERT INTO charges(job_ref,type,amount,taxable,source,status) VALUES(?,?,?,?,?,?)", get(r,0), get(r,1), money(get(r,2)), bool(get(r,3)), get(r,4), get(r,5));
                for (String[] r : seed("tblTransactions.csv")) db.update("INSERT INTO trans(date,type,ref,bl,job_ref,debit,credit,source) VALUES(?,?,?,?,?,?,?,?)", get(r,0), get(r,1), get(r,2), get(r,3), get(r,4), money(get(r,5)), money(get(r,6)), get(r,7));
                for (String[] r : seed("tblChargeTypes.csv")) db.update("INSERT INTO types(name,nature,tracked,sort_order) VALUES(?,?,?,?)", get(r,0), get(r,1), bool(get(r,2)), integer(get(r,3)));
                for (String[] r : seed("tblRates.csv")) db.update("INSERT INTO rates(band,size,item,rate,basis) VALUES(?,?,?,?,?)", get(r,0), get(r,1), get(r,2), money(get(r,3)), get(r,4));
            }
            db.setMeta("loaded", fromCsv ? "csv" : "seed");
            return null;
        });
        if (fromCsv) {   // keep the old files, out of the way
            Path old = dir.resolve("old-csv-files"); Files.createDirectories(old);
            for (String n : new String[]{"jobs", "charges", "trans", "types", "rates", "users", "audit", "resets"}) {
                Path p = dir.resolve(n + ".csv"); if (Files.exists(p)) Files.move(p, old.resolve(n + ".csv"), StandardCopyOption.REPLACE_EXISTING);
            }
            return "Imported your existing data from the CSV files (kept in data/old-csv-files).";
        }
        return "Loaded the starting data.";
    }
}
