package org.lolobored.bankstatements.service.investment.ocbc;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One row of OCBC's Wealth Portfolio transactions.
 *
 * @param reference shared by the rows of one operation, such as a loan's interest and repayment
 * @param fund null for a row that isn't about a fund
 * @param units null unless units changed hands
 * @param price per unit, null unless units changed hands
 * @param amount what the row did to the account's cash, except on a SELL row, where it is negative
 *     and repeats the cash of the Securities Sale
 */
public record WealthRow(
    String reference,
    LocalDate date,
    String type,
    String fund,
    BigDecimal units,
    BigDecimal price,
    BigDecimal amount) {}
