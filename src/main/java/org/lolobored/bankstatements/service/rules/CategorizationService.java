package org.lolobored.bankstatements.service.rules;

import java.time.LocalDate;
import java.util.List;

/** Prepares a {@link Categorizer} from Banktivity's rules and recent history. */
public interface CategorizationService {

  /**
   * Reads the import rules, templates and categories, and learns from the given accounts' lines
   * since {@code since}.
   */
  Categorizer load(List<String> banktivityAccounts, LocalDate since);
}
