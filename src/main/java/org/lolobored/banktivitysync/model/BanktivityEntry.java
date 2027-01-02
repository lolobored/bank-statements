package org.lolobored.banktivitysync.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One line of a Banktivity account, as read through banktivity-cli.
 *
 * @param date the transaction date in Banktivity
 * @param amount the line's amount in the account's currency
 * @param title the payee/title shown in Banktivity (possibly renamed by an import rule)
 * @param rawDetails the bank's original description from the import record, or null for a manual
 *     entry
 * @param lineId the line's id in the vault
 * @param cleared whether the line is marked as cleared
 */
public record BanktivityEntry(
    LocalDate date,
    BigDecimal amount,
    String title,
    String rawDetails,
    long lineId,
    boolean cleared) {

  /** Whether it has no text of its own: neither a memo nor a bank's description. */
  public boolean hasNoDetails() {
    return rawDetails == null || rawDetails.isBlank();
  }

  /** The best label to compare a bank download against: the raw import text when there is one. */
  public String matchLabel() {
    return rawDetails != null && !rawDetails.isBlank() ? rawDetails : title;
  }
}
