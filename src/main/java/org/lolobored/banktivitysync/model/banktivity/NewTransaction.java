package org.lolobored.banktivitysync.model.banktivity;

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
   * @param memo the bank's description, which goes in the line's import record; null for a line the
   *     bank didn't give, which has no record and is only cleared when it has an income
   * @param security what was sold or paid income; null for plain cash
   */
  public record Line(String account, BigDecimal amount, String memo, Security security) {

    public Line(String account, BigDecimal amount, String memo) {
      this(account, amount, memo, null);
    }
  }

  /**
   * @param units always positive, null for a dividend, as are the price and the fee
   * @param income what a dividend paid into another account, whose line has the cash: this line's
   *     amount is then 0. Null for anything else
   * @param paidOut whether a sale paid the transaction's category, such as a fee. This line's
   *     amount is then minus the proceeds, as Banktivity stores it, and the account's cash doesn't
   *     change
   * @param reinvested whether a dividend of the transaction's category bought these units. This
   *     line's amount is then what they were worth, and the account's cash doesn't change
   */
  public record Security(
      String symbol,
      BigDecimal units,
      BigDecimal price,
      BigDecimal fee,
      BigDecimal income,
      boolean paidOut,
      boolean reinvested) {

    public Security(
        String symbol, BigDecimal units, BigDecimal price, BigDecimal fee, BigDecimal income) {
      this(symbol, units, price, fee, income, false, false);
    }

    public Security(String symbol, BigDecimal units, BigDecimal price, BigDecimal fee) {
      this(symbol, units, price, fee, null);
    }

    public static Security paidOut(String symbol, BigDecimal units, BigDecimal price) {
      return new Security(symbol, units, price, BigDecimal.ZERO, null, true, false);
    }

    public static Security reinvested(String symbol, BigDecimal units, BigDecimal price) {
      return new Security(symbol, units, price, BigDecimal.ZERO, null, false, true);
    }
  }
}
