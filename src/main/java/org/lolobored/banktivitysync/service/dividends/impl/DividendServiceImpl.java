package org.lolobored.banktivitysync.service.dividends.impl;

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
import org.springframework.stereotype.Service;

@Service
public class DividendServiceImpl implements DividendService {

  private static final String CATEGORY = "Investment Income";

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
        unclear.put(credit.transaction(), "no dividend of this amount");
      } else if (credit.policies().size() == 1
          && candidates.size() == 1
          && possible.get(candidates.get(0)) == 1) {
        matched.put(credit.transaction(), candidates.get(0));
      } else {
        unclear.put(credit.transaction(), "several possible");
      }
    }

    // without a bank's download, a missing credit says nothing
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
