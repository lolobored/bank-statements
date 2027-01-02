package org.lolobored.banktivitysync.service.banktivity;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.banktivity.StoredTransaction;

/**
 * Changes Banktivity. banktivity-cli refuses every change while Banktivity is open, which is
 * reported as a {@link BanktivityException} like any other failure.
 */
public interface BanktivityWriter {

  /** How banktivity-cli says that a transaction was refused, and that it created none. */
  String NOTHING_IMPORTED = "Nothing was imported";

  /** How banktivity-cli says that it refused to match a line, and changed nothing. */
  String NOTHING_MATCHED = "Nothing was matched";

  /** How it says that it refused to unmatch a line, and changed nothing. */
  String NOTHING_UNMATCHED = "Nothing was unmatched";

  /** How it says that a line to unmatch isn't matched. */
  String NOT_MATCHED = "has no import record";

  /** Whether Banktivity is running: nothing can be changed until it is closed. */
  boolean isOpen();

  /**
   * The vault that would be changed.
   *
   * @throws BanktivityException if it isn't set and there isn't exactly one
   */
  Path vault();

  /** Whether the installed banktivity-cli has the import command. */
  boolean canImport();

  /** Whether it can also import a dividend whose cash goes to another account. */
  boolean canImportIncome();

  /** Whether it can also import a sale that pays a category, such as a fee. */
  boolean canImportFees();

  /** Whether it can also import a dividend that bought units. */
  boolean canImportReinvested();

  /** Whether it can also mark an existing line as matched. */
  boolean canMatch();

  /**
   * Clears a line the user entered, and shows it as matched with the bank's download. Nothing else
   * of its transaction changes. When this fails with {@link #NOTHING_MATCHED} in the message, the
   * line wasn't changed.
   *
   * @param amount what the bank shows, which has to be the line's amount
   * @param details the bank's own description
   */
  void match(long lineId, BigDecimal amount, LocalDate date, String details);

  /** Reverses {@link #match}, given the same description. */
  void unmatch(long lineId, String details);

  /**
   * Creates the transactions as Banktivity's own import does: cleared, and shown as new, or as
   * matched for the second side of a transfer. When this fails with {@link #NOTHING_IMPORTED} in
   * the message, none was created.
   *
   * @return the ids of the new transactions, in the same order
   */
  List<Long> importAll(List<NewTransaction> transactions);

  /** The transaction with this id, or empty when there is none any more. */
  Optional<StoredTransaction> find(long transactionId);

  void delete(long transactionId);

  /** Imports one price per date, replacing the price Banktivity has for a date if it differs. */
  ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices);

  /** Whether the CLI refused a write because Banktivity has the vault open. */
  static boolean isVaultOpen(BanktivityException e) {
    return e.getMessage() != null && e.getMessage().contains("currently open");
  }
}
