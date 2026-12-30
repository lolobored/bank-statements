package org.lolobored.bankstatements.service.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.lolobored.bankstatements.model.BanktivityEntry;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.ScheduledTransaction;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;

/** Read-only access to the transactions already in Banktivity. */
public interface BanktivityService {

  /**
   * Sets where banktivity-cli and the vault are.
   *
   * @param cliPath path to the banktivity-cli binary, or null to auto-detect
   * @param vaultPath path to the .bank8 vault, or null for the CLI's default vault
   */
  void configure(String cliPath, String vaultPath);

  /**
   * Returns the names of every account in the vault.
   *
   * @throws BanktivityException if the CLI cannot be run or reports an error
   */
  Set<String> accountNames();

  /**
   * Returns the lines of a Banktivity account dated between {@code from} and {@code to}
   * (inclusive). The raw import description is fetched only for lines whose amount is in {@code
   * amountsOfInterest}, since that costs one CLI call per line.
   *
   * @throws BanktivityException if the CLI cannot be run or reports an error
   */
  List<BanktivityEntry> findEntries(
      String accountName, LocalDate from, LocalDate to, Set<BigDecimal> amountsOfInterest);

  /**
   * Returns every line of a Banktivity account dated on or after {@code from}, each with the bank's
   * original description (one CLI call per line).
   */
  List<BanktivityLine> lines(String accountName, LocalDate from);

  List<ImportRule> importRules();

  List<TransactionTemplate> templates();

  List<Category> categories();

  /** Returns every revision of every scheduled transaction, including ended ones. */
  List<ScheduledTransaction> scheduledTransactions();
}
