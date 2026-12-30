package org.lolobored.bankstatements.service.banktivity;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.lolobored.bankstatements.model.banktivity.NewTransaction;
import org.lolobored.bankstatements.model.banktivity.StoredTransaction;

/**
 * Changes Banktivity. banktivity-cli refuses every change while Banktivity is open, which is
 * reported as a {@link BanktivityException} like any other failure.
 */
public interface BanktivityWriter {

  /** How banktivity-cli says that a transaction was refused, and that it created none. */
  String NOTHING_IMPORTED = "Nothing was imported";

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
}
