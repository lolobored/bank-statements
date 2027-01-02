package org.lolobored.banktivitysync.service.dividends.impl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dividends.DividendMatches;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.dividends.DividendTable;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class DividendServiceImpl implements DividendService {

  private static final String CATEGORY = "Investment Income";

  private final Logger logger = LoggerFactory.getLogger(DividendServiceImpl.class);

  /**
   * A credit of one or more policies.
   *
   * @param policies the numbers its text has
   * @param dividends those it may be the credit of
   */
  private record Credit(
      Transaction transaction, Set<String> policies, List<PolicyDividend> dividends) {}

  @Override
  public DividendMatches match(
      List<Account> policies,
      List<PolicyDividend> dividends,
      List<Statement> statements,
      LocalDate today) {
    Map<String, Pattern> numbers = numbers(policies);
    List<PolicyDividend> wanted =
        dividends.stream().filter(dividend -> numbers.containsKey(dividend.policy())).toList();
    List<Credit> credits = credits(numbers, wanted, statements);

    // by identity: two dividends or two transactions may be equal
    Map<PolicyDividend, Integer> possible = new IdentityHashMap<>();
    for (Credit credit : credits) {
      for (PolicyDividend dividend : credit.dividends()) {
        possible.merge(dividend, 1, Integer::sum);
      }
    }

    Map<Transaction, PolicyDividend> matched = new IdentityHashMap<>();
    Map<Transaction, String> unclear = new IdentityHashMap<>();
    for (Credit credit : credits) {
      List<PolicyDividend> candidates = credit.dividends();
      if (candidates.isEmpty()) {
        unclear.put(credit.transaction(), "no matching dividend");
      } else if (credit.policies().size() == 1
          && candidates.size() == 1
          && possible.get(candidates.get(0)) == 1) {
        matched.put(credit.transaction(), candidates.get(0));
      } else {
        unclear.put(credit.transaction(), "several possible");
      }
    }

    // without a bank's download, a missing credit says nothing; see noteExpected for a bank that
    // failed
    boolean banks =
        statements.stream().anyMatch(s -> Statement.DEBIT_ACCOUNT.equals(s.getAccountType()));
    LocalDate oldest = today.minusDays(DividendTable.MAX_DAYS);
    List<PolicyDividend> expected =
        banks
            ? wanted.stream()
                .filter(dividend -> !possible.containsKey(dividend))
                .filter(dividend -> !dividend.paid().isBefore(oldest))
                .toList()
            : List.of();
    return new DividendMatches(matched, unclear, expected);
  }

  @Override
  public boolean plan(
      ImportPlan plan, String cashAccount, Transaction credit, DividendMatches matches) {
    PolicyDividend dividend = matches.matched().get(credit);
    if (dividend != null) {
      NewTransaction.Security fund =
          new NewTransaction.Security(dividend.symbol(), null, null, null, dividend.amount());
      addReady(
          plan,
          cashAccount,
          credit,
          dividend.symbol(),
          List.of(
              new NewTransaction.Line(cashAccount, credit.getAmount(), credit.getLabel()),
              // no cash goes through the policy's account
              new NewTransaction.Line(dividend.banktivityAccount(), BigDecimal.ZERO, null, fund)));
      return true;
    }
    String reason = matches.unclear().get(credit);
    if (reason == null) return false;
    // without the bank's text, which has the policy's number
    String note =
        credit.getDate()
            + " "
            + credit.getAmount().toPlainString()
            + ", credit of a policy: "
            + reason;
    plan.note("Not created, to check by hand: " + cashAccount, note);
    plan.hold(cashAccount);
    logger.warn("Not created in [{}]: {}", cashAccount, note);
    return true;
  }

  @Override
  public void noteExpected(ImportPlan plan, DividendMatches matches) {
    if (!plan.getNotDownloaded().isEmpty()) return;
    for (PolicyDividend dividend : matches.expected()) {
      String note =
          dividend.paid()
              + " "
              + dividend.amount().toPlainString()
              + " "
              + dividend.currency()
              + " of ["
              + dividend.symbol()
              + "] in ["
              + dividend.banktivityAccount()
              + "]";
      plan.note("Dividends expected", note);
      logger.info("Dividend expected: {}", note);
    }
  }

  @Override
  public void planReceived(
      ImportPlan plan, String account, Transaction tx, InvestmentEntry.Dividend dividend) {
    NewTransaction.Security fund = new NewTransaction.Security(dividend.symbol(), null, null, null);
    addReady(
        plan,
        account,
        tx,
        dividend.symbol(),
        List.of(new NewTransaction.Line(account, tx.getAmount(), tx.getLabel(), fund)));
  }

  private static void addReady(
      ImportPlan plan,
      String account,
      Transaction tx,
      String symbol,
      List<NewTransaction.Line> lines) {
    plan.addReady(
        new ImportPlan.Ready(
            account,
            tx,
            new NewTransaction(tx.getDate(), "Dividend " + symbol, null, lines),
            CATEGORY));
  }

  /** What finds each policy's number in a bank's text: no digit may touch it. */
  private static Map<String, Pattern> numbers(List<Account> policies) {
    Map<String, Pattern> numbers = new LinkedHashMap<>();
    for (Account policy : policies) {
      numbers.put(
          policy.getId(), Pattern.compile("(?<!\\d)" + Pattern.quote(policy.getId()) + "(?!\\d)"));
    }
    return numbers;
  }

  /** Money received by a bank account or card whose text has a policy's number. */
  private static List<Credit> credits(
      Map<String, Pattern> numbers, List<PolicyDividend> dividends, List<Statement> statements) {
    List<Credit> credits = new ArrayList<>();
    for (Statement statement : statements) {
      for (Transaction transaction : statement.getTransactions()) {
        String text = transaction.getLabel();
        if (transaction.getInvestment() != null
            || transaction.getAmount().signum() <= 0
            || text == null) continue;

        Set<String> policies =
            numbers.entrySet().stream()
                .filter(number -> number.getValue().matcher(text).find())
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
        if (policies.isEmpty()) continue;

        List<PolicyDividend> candidates =
            dividends.stream()
                .filter(dividend -> policies.contains(dividend.policy()))
                .filter(dividend -> isCreditOf(transaction, statement.getCurrency(), dividend))
                .toList();
        credits.add(new Credit(transaction, policies, candidates));
      }
    }
    return credits;
  }

  private static boolean isCreditOf(
      Transaction transaction, String currency, PolicyDividend dividend) {
    long days = ChronoUnit.DAYS.between(dividend.paid(), transaction.getDate());
    return dividend.amount().compareTo(transaction.getAmount()) == 0
        && dividend.currency().equals(currency)
        && days >= 0
        && days <= DividendTable.MAX_DAYS;
  }
}
