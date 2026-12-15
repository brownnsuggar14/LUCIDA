package com.twellium;

import java.math.BigDecimal;

/** version = counts every save; it is how two people editing the same record are told apart (see Store.updateJob). */
record Job(String ref, String type, String order, String bl, String goods, int containers, String size, String status,
           String invoiceNo, String invoiceDate, boolean onStatement, BigDecimal advance, String source, String notes,
           int version, String updatedBy, String updatedAt) {}

record Charge(int id, String jobRef, String type, BigDecimal amount, boolean taxable, String source, String status, int version) {}

record Tran(int id, String date, String type, String ref, String bl, String jobRef, BigDecimal debit, BigDecimal credit, String source) {}

record CType(String name, String nature, boolean tracked, int order) {}

record Rate(String band, String size, String item, BigDecimal rate, String basis) {}

record Totals(BigDecimal captured, BigDecimal taxable, BigDecimal levies, BigDecimal vat, BigDecimal gross, BigDecimal advance,
              BigDecimal balance, BigDecimal notCaptured, BigDecimal invoiced, BigDecimal received, BigDecimal stmtBalance) {}
