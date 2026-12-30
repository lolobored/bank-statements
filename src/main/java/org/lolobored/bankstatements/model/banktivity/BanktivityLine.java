package org.lolobored.bankstatements.model.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One line of a Banktivity account with what the rest of its transaction says about it.
 *
 * @param otherAccounts names of the transaction's other lines: one category for a categorised line,
 *     an account for a transfer, several for a split
 * @param rawDetails the bank's original description, or null for a manual entry
 */
public record BanktivityLine(
    LocalDate date,
    BigDecimal amount,
    String title,
    List<String> otherAccounts,
    String rawDetails) {}
