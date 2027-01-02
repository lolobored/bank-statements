package org.lolobored.banktivitysync.service.dividends;

import java.time.LocalDate;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry;
import org.lolobored.banktivitysync.service.rules.ImportPlan;

/** The dividends of every site: how they are found, and what they become in Banktivity. */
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

  /**
   * Adds the credit to the plan, or holds it with a note when its dividend isn't clear. Nothing is
   * created then, and the next run finds it again.
   *
   * @param cashAccount the Banktivity account it was paid into
   * @return false when it isn't a policy's credit: nothing was done
   */
  boolean plan(ImportPlan plan, String cashAccount, Transaction credit, DividendMatches matches);

  /**
   * Notes the dividends that aren't credited yet. None when an account of the plan wasn't
   * downloaded: the credits may be there.
   */
  void noteExpected(ImportPlan plan, DividendMatches matches);

  /** Adds a dividend whose cash stays in the investment account, such as OCBC's. */
  void planReceived(
      ImportPlan plan, String account, Transaction tx, InvestmentEntry.Dividend dividend);
}
