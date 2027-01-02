package org.lolobored.banktivitysync.service.investment.policy;

/** A row of a Royal London policy's transactions: the raw texts of its cells. */
public record RoyalLondonTransactionRow(
    String date, String fund, String type, String amount, String price, String units) {}
