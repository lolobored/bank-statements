package org.lolobored.banktivitysync.service.dividends;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lolobored.banktivitysync.model.Transaction;

/**
 * What the downloaded credits are. MAX_DAYS is DividendTable's.
 *
 * @param matched the dividend of each credit that has exactly one. By identity
 * @param unclear why each other credit of a policy has none. By identity
 * @param byHand the credits that were entered in Banktivity by hand. By identity
 * @param expected paid at most MAX_DAYS ago or later, without any possible credit
 */
public record DividendMatches(
    Map<Transaction, PolicyDividend> matched,
    Map<Transaction, String> unclear,
    Set<Transaction> byHand,
    List<PolicyDividend> expected) {

  /** Only counts: the credits' texts have the policies' numbers. */
  @Override
  public String toString() {
    return "DividendMatches[matched="
        + matched.size()
        + ", unclear="
        + unclear.size()
        + ", byHand="
        + byHand.size()
        + ", expected="
        + expected.size()
        + "]";
  }
}
