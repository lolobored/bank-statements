package org.lolobored.banktivitysync.service.dividends.impl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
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

  /** A credit, and a line of Banktivity that may be its entry by hand. */
  private record Entry(Transaction credit, BanktivityLine line, long days) {}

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
        unclear.put(credit.transaction(), "no matching dividend was read");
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
    return new DividendMatches(matched, unclear, Set.of(), expected);
  }

  @Override
  public DividendMatches compare(
      DividendMatches matches,
      List<Account> policies,
      Collection<Statement> statements,
      Map<String, Account> accountSettings,
      Map<String, List<BanktivityLine>> existing,
      DedupReport report) {
    Set<Transaction> byHand =
        byHand(matches, policies, statements, accountSettings, existing, report);
    Map<Transaction, PolicyDividend> matched = new IdentityHashMap<>(matches.matched());
    Map<Transaction, String> unclear = new IdentityHashMap<>(matches.unclear());
    byHand.forEach(matched::remove);
    byHand.forEach(unclear::remove);
    report
        .getSuspects()
        .forEach(suspect -> {
          if (matched.remove(suspect.tx()) == null) return;
          // not the warning: it quotes the entry, which may have a policy's number
          unclear.put(
              suspect.tx(), "maybe already in Banktivity: same amount on " + suspect.matchDate());
        });
    return new DividendMatches(matched, unclear, byHand, matches.expected());
  }

  /**
   * Nearest dates first, as in duplicate detection: a line is the entry of one credit. It may be
   * dated from the payment to the credit, and the account's tolerance around them.
   */
  private static Set<Transaction> byHand(
      DividendMatches matches,
      List<Account> policies,
      Collection<Statement> statements,
      Map<String, Account> accountSettings,
      Map<String, List<BanktivityLine>> existing,
      DedupReport report) {
    Set<String> policyAccounts =
        policies.stream().map(Account::getBanktivityAccount).collect(Collectors.toSet());
    Map<String, List<BanktivityLine>> linesByAccount = new HashMap<>();
    existing.forEach(
        (account, lines) -> linesByAccount.put(account, enteredByHand(account, lines, report)));

    List<Entry> entries = new ArrayList<>();
    for (Statement statement : statements) {
      Account account = accountSettings.get(statement.getAccountNumber());
      int tolerance = TransactionDeduplicationService.dateTolerance(account);
      List<BanktivityLine> lines =
          linesByAccount.getOrDefault(account.getBanktivityAccount(), List.of());
      for (Transaction credit : statement.getTransactions()) {
        PolicyDividend dividend = matches.matched().get(credit);
        if (dividend == null && !matches.unclear().containsKey(credit)) continue;
        Set<String> wanted =
            dividend != null ? Set.of(dividend.banktivityAccount()) : policyAccounts;
        LocalDate paid =
            dividend != null ? dividend.paid() : credit.getDate().minusDays(DividendTable.MAX_DAYS);
        LocalDate from = paid.minusDays(tolerance);
        LocalDate to = credit.getDate().plusDays(tolerance);
        for (BanktivityLine line : lines) {
          if (!line.date().isBefore(from)
              && !line.date().isAfter(to)
              && line.amount().compareTo(credit.getAmount()) == 0
              && line.otherAccounts().stream().anyMatch(wanted::contains)) {
            long days = Math.abs(ChronoUnit.DAYS.between(line.date(), credit.getDate()));
            entries.add(new Entry(credit, line, days));
          }
        }
      }
    }
    entries.sort(Comparator.comparingLong(Entry::days));

    // by identity: two credits or two lines may be equal
    Set<Transaction> credits = Collections.newSetFromMap(new IdentityHashMap<>());
    Set<BanktivityLine> used = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Entry entry : entries) {
      if (credits.contains(entry.credit()) || used.contains(entry.line())) continue;
      credits.add(entry.credit());
      used.add(entry.line());
    }
    return credits;
  }

  /** The lines without a bank's text, except those duplicate detection found a download for. */
  private static List<BanktivityLine> enteredByHand(
      String account, List<BanktivityLine> lines, DedupReport report) {
    List<BanktivityLine> free =
        new ArrayList<>(
            lines.stream()
                .filter(line -> line.rawDetails() == null || line.rawDetails().isBlank())
                .toList());
    report.getSections().stream()
        .filter(section -> account.equals(section.getBanktivityAccount()))
        .flatMap(section -> section.getMatched().stream())
        .forEach(row ->
            free.stream()
                .filter(line ->
                    line.date().equals(row.matchDate())
                        && line.amount().compareTo(row.tx().getAmount()) == 0
                        && line.title().equals(Objects.requireNonNullElse(row.matchLabel(), "")))
                .findFirst()
                // equal lines are interchangeable
                .ifPresent(free::remove));
    return free;
  }

  @Override
  public boolean plan(
      ImportPlan plan, String cashAccount, Transaction credit, DividendMatches matches) {
    if (matches.byHand().contains(credit)) {
      logger.info(
          "Already in Banktivity [{}], entered by hand: {} {}",
          cashAccount,
          credit.getDate(),
          credit.getAmount().toPlainString());
      return true;
    }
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

  /**
   * What finds each policy's number in a bank's text, whatever the spaces and hyphens in either: no
   * digit may touch it.
   */
  private static Map<String, Pattern> numbers(List<Account> policies) {
    Map<String, Pattern> numbers = new LinkedHashMap<>();
    for (Account policy : policies) {
      String number =
          policy
              .getId()
              .replaceAll("[ -]", "")
              .chars()
              .mapToObj(c -> Pattern.quote(String.valueOf((char) c)))
              .collect(Collectors.joining("[ -]*"));
      // it would be found everywhere
      if (number.isEmpty()) continue;
      numbers.put(policy.getId(), Pattern.compile("(?<!\\d)" + number + "(?!\\d)"));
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
