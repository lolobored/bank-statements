package org.lolobored.bankstatements.service.rules;

import java.util.List;

/**
 * The payee and category chosen for a new transaction.
 *
 * @param category a category name; null when none could be chosen (Banktivity's "Unknown")
 * @param transferAccount the other account when the transaction is a transfer, else null
 * @param source how the choice was made, for the report
 * @param reviewReasons why the transaction should be checked by hand; empty when confident
 */
public record ImportSuggestion(
    String payee,
    String category,
    String transferAccount,
    String source,
    List<String> reviewReasons) {

  public boolean needsReview() {
    return !reviewReasons.isEmpty();
  }
}
