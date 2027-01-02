package org.lolobored.banktivitysync.service.dividends;

/** A dividend as a policy's page shows it: the raw texts of the row's cells. */
public record DividendRow(String fund, String method, String payment) {}
