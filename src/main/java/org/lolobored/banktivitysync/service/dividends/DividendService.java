package org.lolobored.banktivitysync.service.dividends;

import java.time.LocalDate;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;

/** Finds the bank credits of the policies' dividends. */
public interface DividendService {

  /**
   * @param policies the policies that have a Banktivity account
   * @param statements everything downloaded, before duplicate detection
   */
  DividendMatches match(
      List<Account> policies,
      List<PolicyDividend> dividends,
      List<Statement> statements,
      LocalDate today);
}
