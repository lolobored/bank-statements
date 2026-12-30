package org.lolobored.bankstatements.model.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A transaction to create in Banktivity.
 *
 * @param categoryId null for a transfer, or for no category (Banktivity's "Unknown")
 * @param lines one line per real account: two for a transfer
 */
public record NewTransaction(LocalDate date, String title, Long categoryId, List<Line> lines) {

  /**
   * @param memo the bank's description, which goes in the line's import record
   */
  public record Line(String account, BigDecimal amount, String memo) {}
}
