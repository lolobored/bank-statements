package org.lolobored.banktivitysync.service.dedup;

import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;

public interface TransactionDeduplicationService {

  /** Days a transaction's date may differ when the account doesn't set {@code dateTolerance}. */
  int DEFAULT_DATE_TOLERANCE = 5;

  static int dateTolerance(Account account) {
    return account.getDateTolerance() != null ? account.getDateTolerance() : DEFAULT_DATE_TOLERANCE;
  }

  /**
   * Drops the transactions that are already in Banktivity, and records every decision in {@code
   * report}. An account Banktivity can't be read for keeps all its transactions and is reported as
   * {@link DedupReport.Mode#BANKTIVITY_UNREADABLE}: they must not be imported.
   *
   * @param accountSettings the account's settings by statement account number, for every statement
   */
  List<Statement> dropKnown(
      List<Statement> statements, Map<String, Account> accountSettings, DedupReport report);
}
