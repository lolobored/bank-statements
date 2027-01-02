package org.lolobored.banktivitysync.service.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.ImportRule;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;
import org.lolobored.banktivitysync.model.banktivity.ScheduledTransaction;
import org.lolobored.banktivitysync.model.banktivity.Security;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.model.banktivity.TransactionTemplate;

/** Read-only access to what is already in Banktivity. */
public interface BanktivityService {

  /**
   * Sets where banktivity-cli and the vault are.
   *
   * @param cliPath path to the banktivity-cli binary, or null to auto-detect
   * @param vaultPath path to the .bank8 vault, or null for the one in BANKTIVITY_FILE_PATH, else
   *     the single Banktivity 10 vault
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
   * (inclusive). The raw import description is given only for lines whose amount is in {@code
   * amountsOfInterest}.
   *
   * @throws BanktivityException if the CLI cannot be run or reports an error
   */
  List<BanktivityEntry> findEntries(
      String accountName, LocalDate from, LocalDate to, Set<BigDecimal> amountsOfInterest);

  /**
   * Returns every line of a Banktivity account dated on or after {@code from}, each with the bank's
   * original description.
   */
  List<BanktivityLine> lines(String accountName, LocalDate from);

  List<ImportRule> importRules();

  List<TransactionTemplate> templates();

  List<Category> categories();

  /** Returns every revision of every scheduled transaction, including ended ones. */
  List<ScheduledTransaction> scheduledTransactions();

  /** Returns the cash and the units an investment account has now. */
  InvestmentPosition position(String accountName);

  /** Returns every security in the vault. */
  List<Security> securities();

  /** The most recent price Banktivity has for a security on or before a date. */
  Optional<StoredPrice> latestPrice(String symbol, LocalDate date);

  /** The account's purchases and sales of units since this date, included. */
  List<BanktivityTrade> trades(String accountName, LocalDate from);
}
