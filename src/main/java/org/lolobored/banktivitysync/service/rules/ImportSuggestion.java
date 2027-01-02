package org.lolobored.banktivitysync.service.rules;

import java.util.List;

/**
 * The payee and category chosen for a new transaction.
 *
 * @param category a category name; null when none could be chosen (Banktivity's "Unknown")
 * @param transferAccount the other account of a transfer; null when it isn't one or when unknown
 * @param transfer whether the transaction is a transfer between accounts
 * @param source how the choice was made, for the report
 * @param reviewReasons why the transaction should be checked by hand; empty when confident
 */
public record ImportSuggestion(
    String payee,
    String category,
    String transferAccount,
    boolean transfer,
    String source,
    List<String> reviewReasons) {

  public boolean needsReview() {
    return !reviewReasons.isEmpty();
  }
}
