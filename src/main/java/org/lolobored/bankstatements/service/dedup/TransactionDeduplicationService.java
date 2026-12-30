package org.lolobored.bankstatements.service.dedup;

import java.io.File;
import java.util.List;
import java.util.Map;
import org.lolobored.bankstatements.model.Statement;
import org.lolobored.bankstatements.model.config.Account;

public interface TransactionDeduplicationService {

  /** Days a transaction's date may differ when the account doesn't set {@code dateTolerance}. */
  int DEFAULT_DATE_TOLERANCE = 5;

  /**
   * Compares each statement's transactions against a persisted history, drops near-duplicates, and
   * updates the history with newly-seen transactions.
   *
   * @param statements filtered statements from this run
   * @param historyDir directory where per-account history JSON files are stored
   * @param accountSettings map of post-filter account number → Account config (for per-account
   *     tolerances)
   */
  default List<Statement> deduplicateAndUpdate(
      List<Statement> statements, File historyDir, Map<String, Account> accountSettings) {
    return deduplicateAndUpdate(statements, historyDir, accountSettings, null);
  }

  /**
   * Same as {@link #deduplicateAndUpdate(List, File, Map)}, also recording every decision in {@code
   * report} when it is not null.
   */
  List<Statement> deduplicateAndUpdate(
      List<Statement> statements,
      File historyDir,
      Map<String, Account> accountSettings,
      DedupReport report);
}
