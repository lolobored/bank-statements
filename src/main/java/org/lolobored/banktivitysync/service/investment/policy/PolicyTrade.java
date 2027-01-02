package org.lolobored.banktivitysync.service.investment.policy;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Units a policy got or sold. Units, price and amount are always positive.
 *
 * @param banktivityAccount the policy's account in Banktivity
 * @param type the insurer's name for it
 * @param dateTolerance how many days away an entry made by hand can be
 */
public record PolicyTrade(
    String banktivityAccount,
    Kind kind,
    String type,
    String symbol,
    LocalDate date,
    BigDecimal units,
    BigDecimal price,
    BigDecimal amount,
    int dateTolerance) {

  public enum Kind {
    /** Paid with the account's cash. */
    PURCHASE,
    /** Paid by selling units, whose proceeds never reach the account. */
    FEE,
    /** Units bought with a dividend that never reached the account. */
    REINVESTED_DIVIDEND
  }

  @Override
  public String toString() {
    return type
        + " of "
        + amount.toPlainString()
        + ": "
        + units.toPlainString()
        + " units of ["
        + symbol
        + "] at "
        + price.toPlainString()
        + " on "
        + date
        + " in ["
        + banktivityAccount
        + "]";
  }
}
