package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What an investment account's rows become in Banktivity. Amounts are the change in its cash,
 * unless said otherwise.
 */
public sealed interface InvestmentEntry {

  String reference();

  /** The bank's name for the kind of operation. */
  String type();

  LocalDate date();

  BigDecimal amount();

  /** Kept in the import record, to recognise the entry: the reference alone isn't unique. */
  default String details() {
    return ((reference() == null ? "" : reference()) + " " + type()).trim();
  }

  record Dividend(String reference, LocalDate date, BigDecimal amount, String symbol)
      implements InvestmentEntry {
    @Override
    public String type() {
      return "Dividends";
    }
  }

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
      implements InvestmentEntry {
    @Override
    public String type() {
      return "SELL";
    }
  }

  /**
   * @param units always positive
   * @param amount the cash spent, negative
   */
  record Buy(
      String reference,
      String type,
      LocalDate date,
      BigDecimal amount,
      String symbol,
      BigDecimal units,
      BigDecimal price)
      implements InvestmentEntry {}

  /**
   * A fee paid by selling units.
   *
   * @param units always positive
   * @param amount what the units were worth, negative
   */
  record Fee(
      String reference,
      String type,
      LocalDate date,
      BigDecimal amount,
      String symbol,
      BigDecimal units,
      BigDecimal price)
      implements InvestmentEntry {}

  /**
   * A dividend that bought units of its own fund, and never reached the account.
   *
   * @param units always positive
   * @param amount what the units were worth, positive
   */
  record ReinvestedDividend(
      String reference,
      String type,
      LocalDate date,
      BigDecimal amount,
      String symbol,
      BigDecimal units,
      BigDecimal price)
      implements InvestmentEntry {}

  /**
   * @param otherAccount null when it has to be found among the other downloads
   */
  record Transfer(
      String reference, String type, LocalDate date, BigDecimal amount, String otherAccount)
      implements InvestmentEntry {}

  record Categorised(
      String reference, String type, LocalDate date, BigDecimal amount, String category)
      implements InvestmentEntry {}
}
