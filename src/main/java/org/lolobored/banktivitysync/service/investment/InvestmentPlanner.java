package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Categorised;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Dividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Sell;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Transfer;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.springframework.stereotype.Service;

/** Takes an investment account's entries through the steps every download goes through. */
@Service
public class InvestmentPlanner {

  private final DividendService dividendService;

  public InvestmentPlanner(DividendService dividendService) {
    this.dividendService = dividendService;
  }

  public static Statement toStatement(
      String accountNumber, String currency, InvestmentDownload download) {
    Statement statement = new Statement();
    statement.setAccountNumber(accountNumber);
    statement.setAccountType(Account.INVESTMENT);
    statement.setCurrency(currency);
    statement.setInvestment(download);
    for (InvestmentEntry entry : download.entries()) {
      Transaction tx = new Transaction();
      tx.setReference(entry.reference());
      tx.setDate(entry.date());
      tx.setAmount(entry.amount());
      tx.setType(entry.amount().signum() < 0 ? Transaction.DEBIT_TYPE : Transaction.CREDIT_TYPE);
      tx.setLabel(entry.details());
      tx.setInvestment(entry);
      statement.addTransaction(tx);
    }
    return statement;
  }

  /**
   * Only a transfer with an unnamed account is left to be paired. The rest is complete, so it must
   * not be taken for the other side of something else.
   *
   * @param cashAccount the account such a transfer is most likely with, or null when unknown
   */
  public void add(ImportPlan plan, String account, Transaction tx, String cashAccount) {
    InvestmentEntry entry = tx.getInvestment();
    switch (entry) {
      case Dividend d -> dividendService.planReceived(plan, account, tx, d);
      case Sell s ->
          ready(
              plan,
              account,
              tx,
              "Sell " + s.symbol(),
              null,
              new NewTransaction.Security(s.symbol(), s.units(), s.price(), s.fee()));
      case Categorised c -> ready(plan, account, tx, c.type(), c.category(), null);
      case Transfer t when t.otherAccount() != null -> {
        BigDecimal other = t.amount().negate();
        plan.addReady(
            new ImportPlan.Ready(
                account,
                tx,
                new NewTransaction(
                    t.date(),
                    t.type(),
                    null,
                    List.of(
                        new NewTransaction.Line(account, t.amount(), t.details()),
                        // the bank gives no line for it
                        new NewTransaction.Line(t.otherAccount(), other, null))),
                null));
      }
      case Transfer t ->
          plan.add(
              account,
              tx,
              new ImportSuggestion(t.type(), null, cashAccount, true, "bank's type", List.of()));
    }
  }

  private static void ready(
      ImportPlan plan,
      String account,
      Transaction tx,
      String title,
      String category,
      NewTransaction.Security security) {
    NewTransaction.Line line =
        new NewTransaction.Line(account, tx.getAmount(), tx.getLabel(), security);
    plan.addReady(
        new ImportPlan.Ready(
            account, tx, new NewTransaction(tx.getDate(), title, null, List.of(line)), category));
  }
}
