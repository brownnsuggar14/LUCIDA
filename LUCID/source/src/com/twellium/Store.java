package com.twellium;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Jobs, charges, statement lines, charge types and rates, kept in the SQLite database. */
final class Store {
    static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);
    private final Db db;

    Store(Db db, Path dir) throws IOException {
        this.db = db;
        String msg = Migrate.run(db, dir);
        if (msg != null) System.out.println(msg);
    }

    private static BigDecimal m(String s) { return s == null || s.isBlank() ? ZERO : new BigDecimal(s).setScale(2, RoundingMode.HALF_UP); }

    // ---------- row readers ----------
    private static Job job(ResultSet r) throws SQLException {
        return new Job(r.getString("ref"), r.getString("type"), r.getString("order_no"), r.getString("bl"), r.getString("goods"), r.getInt("containers"), r.getString("size"),
            r.getString("status"), r.getString("invoice_no"), r.getString("invoice_date"), r.getInt("on_statement") == 1, m(r.getString("advance")), r.getString("source"),
            r.getString("notes"), r.getInt("version"), r.getString("updated_by"), r.getString("updated_at"));
    }
    private static Charge charge(ResultSet r) throws SQLException {
        return new Charge(r.getInt("id"), r.getString("job_ref"), r.getString("type"), m(r.getString("amount")), r.getInt("taxable") == 1, r.getString("source"), r.getString("status"), r.getInt("version"));
    }
    private static Tran tran(ResultSet r) throws SQLException {
        return new Tran(r.getInt("id"), r.getString("date"), r.getString("type"), r.getString("ref"), r.getString("bl"), r.getString("job_ref"), m(r.getString("debit")), m(r.getString("credit")), r.getString("source"));
    }

    // ---------- reading ----------
    List<Job> jobs() { return db.query("SELECT * FROM jobs ORDER BY type, ref", Store::job); }
    Optional<Job> job(String ref) { return db.one("SELECT * FROM jobs WHERE ref = ?", Store::job, ref); }
    List<Charge> charges(String ref) {
        return db.query("SELECT c.* FROM charges c LEFT JOIN types t ON t.name = c.type WHERE c.job_ref = ? ORDER BY COALESCE(t.sort_order, 99), c.id", Store::charge, ref);
    }
    Optional<Charge> charge(int id) { return db.one("SELECT * FROM charges WHERE id = ?", Store::charge, id); }
    List<Tran> trans() { return db.query("SELECT * FROM trans ORDER BY date, id", Store::tran); }
    List<Tran> trans(String ref) { return db.query("SELECT * FROM trans WHERE job_ref = ? ORDER BY date, id", Store::tran, ref); }
    List<CType> types() { return db.query("SELECT * FROM types ORDER BY sort_order", r -> new CType(r.getString("name"), r.getString("nature"), r.getInt("tracked") == 1, r.getInt("sort_order"))); }
    List<Rate> rates() { return db.query("SELECT * FROM rates ORDER BY id", r -> new Rate(r.getString("band"), r.getString("size"), r.getString("item"), m(r.getString("rate")), r.getString("basis"))); }

    Totals totals(Job j) {
        BigDecimal cap = ZERO, tax = ZERO, nc = ZERO, inv = ZERO, rec = ZERO;
        for (Charge c : charges(j.ref())) {
            if ("Paid".equals(c.status())) { cap = cap.add(c.amount()); if (c.taxable()) tax = tax.add(c.amount()); }
            else nc = nc.add(c.amount());
        }
        for (Tran t : trans(j.ref())) { inv = inv.add(t.debit()); rec = rec.add(t.credit()); }
        BigDecimal levies = tax.multiply(new BigDecimal("0.05")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal vat = tax.multiply(new BigDecimal("0.15")).setScale(2, RoundingMode.HALF_UP);
        BigDecimal gross = cap.add(levies).add(vat);
        return new Totals(cap, tax, levies, vat, gross, j.advance(), gross.subtract(j.advance()), nc, inv, rec, inv.subtract(rec));
    }

    // ---------- changing data ----------
    boolean addJob(Job j, String by) {
        return db.update("INSERT OR IGNORE INTO jobs(ref,type,order_no,bl,goods,containers,size,status,invoice_no,invoice_date,on_statement,advance,source,notes,version,updated_by,updated_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,1,?,?)",
            j.ref(), j.type(), j.order(), j.bl(), j.goods(), j.containers(), j.size(), j.status(), j.invoiceNo(), j.invoiceDate(), j.onStatement(), j.advance(), j.source(), j.notes(), by, Instant.now().toString()) == 1;
    }
    /** Saves only if nobody else saved the job since the caller loaded it (expectedVersion). Returns false on a clash. */
    boolean updateJob(Job j, int expectedVersion, String by) {
        return db.update("UPDATE jobs SET bl=?, goods=?, containers=?, size=?, status=?, invoice_no=?, invoice_date=?, on_statement=?, advance=?, notes=?, version=version+1, updated_by=?, updated_at=? WHERE ref=? AND version=?",
            j.bl(), j.goods(), j.containers(), j.size(), j.status(), j.invoiceNo(), j.invoiceDate(), j.onStatement(), j.advance(), j.notes(), by, Instant.now().toString(), j.ref(), expectedVersion) == 1;
    }
    void addCharge(String ref, String type, BigDecimal amount, boolean taxable, String source, String status) {
        db.update("INSERT INTO charges(job_ref,type,amount,taxable,source,status) VALUES(?,?,?,?,?,?)", ref, type, amount, taxable, source, status);
    }
    boolean updateCharge(int id, BigDecimal amount, String status, int expectedVersion) {
        return db.update("UPDATE charges SET amount=?, status=?, version=version+1 WHERE id=? AND version=?", amount, status, id, expectedVersion) == 1;
    }
    boolean deleteCharge(int id, int expectedVersion) { return db.update("DELETE FROM charges WHERE id=? AND version=?", id, expectedVersion) == 1; }
    void addTran(Tran t) { db.update("INSERT INTO trans(date,type,ref,bl,job_ref,debit,credit,source) VALUES(?,?,?,?,?,?,?,?)", t.date(), t.type(), t.ref(), t.bl(), t.jobRef(), t.debit(), t.credit(), t.source()); }
    boolean deleteTran(int id) { return db.update("DELETE FROM trans WHERE id=?", id) == 1; }
}
