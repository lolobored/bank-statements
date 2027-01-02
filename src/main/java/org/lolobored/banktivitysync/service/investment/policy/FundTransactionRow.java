package org.lolobored.banktivitysync.service.investment.policy;

/**
 * A fund transaction as a policy's page shows it: the raw texts of the row's cells.
 *
 * @param table which of the page's tables it is in, as the page may show them more than once
 */
public record FundTransactionRow(
    int table, String typeAndFund, String date, String priceAndUnits, String amount) {}
