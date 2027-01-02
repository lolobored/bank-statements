package org.lolobored.banktivitysync.service.investment.policy;

/** A fund transaction as a policy's page shows it: the raw texts of the row's cells. */
public record FundTransactionRow(
    String typeAndFund, String date, String priceAndUnits, String amount) {}
