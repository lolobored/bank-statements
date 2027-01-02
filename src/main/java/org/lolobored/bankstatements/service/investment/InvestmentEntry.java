package org.lolobored.bankstatements.service.investment;

import java.math.BigDecimal;
import java.time.LocalDate;

/** What an investment account's rows become in Banktivity. Amounts are the change in its cash. */
public sealed interface InvestmentEntry {

  String reference();

  LocalDate date();

  BigDecimal amount();

  record Dividend(String reference, LocalDate date, BigDecimal amount, String symbol)
      implements InvestmentEntry {}

  /**
   * @param units always positive
   * @param amount the cash received, after the fee
   */
  record Sell(
      String reference,
      LocalDate date,
      BigDecimal amount,
      String symbol,
      BigDecimal units,
      BigDecimal price,
      BigDecimal fee)
      implements InvestmentEntry {}

  /**
   * @param otherAccount null when it has to be found among the other downloads
   */
  record Transfer(String reference, LocalDate date, BigDecimal amount, String otherAccount)
      implements InvestmentEntry {}

  record Categorised(String reference, LocalDate date, BigDecimal amount, String category)
      implements InvestmentEntry {}
}
