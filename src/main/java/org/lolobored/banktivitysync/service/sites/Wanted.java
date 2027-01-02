package org.lolobored.banktivitysync.service.sites;

import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;

/** What a run wants from a site. */
public record Wanted(boolean transactions, boolean prices) {

  public static Wanted of(Site site, Only only) {
    boolean transactions = site.getAccounts().stream().anyMatch(Account::importsTransactions);
    boolean prices =
        !site.getFunds().isEmpty()
            || site.getAccounts().stream().anyMatch(a -> !a.getFunds().isEmpty());
    return new Wanted(transactions && only != Only.PRICES, prices && only != Only.TRANSACTIONS);
  }

  public boolean nothing() {
    return !transactions && !prices;
  }
}
