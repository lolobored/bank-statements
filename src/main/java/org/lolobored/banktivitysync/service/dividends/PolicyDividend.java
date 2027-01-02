package org.lolobored.banktivitysync.service.dividends;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A dividend of a policy, paid into a bank account.
 *
 * @param policy the policy's number, which no log or message may show
 * @param banktivityAccount the policy's account in Banktivity
 */
public record PolicyDividend(
    String policy,
    String banktivityAccount,
    String symbol,
    BigDecimal amount,
    String currency,
    LocalDate paid) {

  @Override
  public String toString() {
    return "dividend of "
        + amount.toPlainString()
        + " "
        + currency
        + " of ["
        + symbol
        + "] paid on "
        + paid
        + " in ["
        + banktivityAccount
        + "]";
  }
}
