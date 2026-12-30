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

  /** Whether Banktivity is running: nothing can be changed until it is closed. */
  boolean isOpen();

  /**
   * The vault that would be changed.
   *
   * @throws BanktivityException if it isn't set and there isn't exactly one
   */
  Path vault();

  /** Creates the transaction and returns its id. */
  long create(NewTransaction transaction);

  /** Adds a tag, which is created if needed. */
  void tag(List<Long> transactionIds, String tag);

  /** The transaction with this id, or empty when there is none any more. */
  Optional<StoredTransaction> find(long transactionId);

  void delete(long transactionId);
}
