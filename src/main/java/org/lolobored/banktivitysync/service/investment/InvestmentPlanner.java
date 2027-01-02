package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Buy;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Categorised;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Dividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Fee;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.ReinvestedDividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Sell;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Transfer;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Takes an investment account's entries through the steps every download goes through. */
@Service
public class InvestmentPlanner {

  private static final Logger logger = LoggerFactory.getLogger(InvestmentPlanner.class);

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
    download.entries().forEach(entry -> statement.addTransaction(toTransaction(entry)));
    return statement;
  }

  private static Transaction toTransaction(InvestmentEntry entry) {
    Transaction tx = new Transaction();
    tx.setReference(entry.reference());
    tx.setDate(entry.date());
    tx.setAmount(entry.amount());
    tx.setType(entry.amount().signum() < 0 ? Transaction.DEBIT_TYPE : Transaction.CREDIT_TYPE);
    tx.setLabel(entry.details());
    tx.setInvestment(entry);
    return tx;
  }

  /**
   * Adds the purchases, fees and reinvested dividends of policies that Banktivity doesn't have.
   * They don't go through duplicate detection, which compares cash: most of them move none.
   *
   * @param existing Banktivity's trades by account, for every account of these trades
   */
  public void addTrades(
      ImportPlan plan, List<PolicyTrade> trades, Map<String, List<BanktivityTrade>> existing) {
    TradeComparison comparison = TradeComparison.of(trades, existing);
    for (TradeComparison.Doubt doubt : comparison.unclear()) {
      PolicyTrade trade = doubt.trade();
      BanktivityTrade entry = doubt.entry();
      String note =
          trade
              + ": Banktivity has "
              + shown(entry.units())
              + " units for "
              + entry.amount().abs().toPlainString()
              + " on "
              + entry.date();
      plan.holdTrade(trade.banktivityAccount(), note);
      logger.warn("Not created in [{}]: {}", trade.banktivityAccount(), note);
    }
    for (PolicyTrade trade : comparison.missing()) {
      add(plan, trade.banktivityAccount(), toTransaction(entry(trade)), null);
    }
  }

  /** Without the error of a binary float, such as 39.999999999999998. */
  private static String shown(BigDecimal units) {
    return units.abs().setScale(6, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
  }

  private static InvestmentEntry entry(PolicyTrade t) {
    BigDecimal amount = t.amount().negate();
    return switch (t.kind()) {
      case PURCHASE ->
          new InvestmentEntry.Buy(
              null, t.type(), t.date(), amount, t.symbol(), t.units(), t.price());
      case FEE ->
          new InvestmentEntry.Fee(
              null, t.type(), t.date(), amount, t.symbol(), t.units(), t.price());
      case REINVESTED_DIVIDEND ->
          new InvestmentEntry.ReinvestedDividend(
              null, t.type(), t.date(), t.amount(), t.symbol(), t.units(), t.price());
    };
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
      case Buy b ->
          ready(
              plan,
              account,
              tx,
              "Buy " + b.symbol(),
              null,
              new NewTransaction.Security(b.symbol(), b.units(), b.price(), BigDecimal.ZERO));
      case Fee f ->
          ready(
              plan,
              account,
              tx,
              "Policy fee " + f.symbol(),
              "Fees",
              NewTransaction.Security.paidOut(f.symbol(), f.units(), f.price()));
      case ReinvestedDividend r ->
          ready(
              plan,
              account,
              tx,
              "Dividend " + r.symbol(),
              DividendService.INCOME_CATEGORY,
              NewTransaction.Security.reinvested(r.symbol(), r.units(), r.price()));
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
