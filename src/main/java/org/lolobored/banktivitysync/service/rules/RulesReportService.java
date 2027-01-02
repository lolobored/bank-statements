package org.lolobored.banktivitysync.service.rules;

import java.time.LocalDate;
import java.util.List;

/** Builds the read-only import rules report. */
public interface RulesReportService {

  /**
   * Reads the given Banktivity accounts' lines since {@code since}, plus the import rules,
   * templates and categories, and compares the rules' suggestions with what was kept.
   */
  RulesReport build(List<String> banktivityAccounts, LocalDate since);
}
