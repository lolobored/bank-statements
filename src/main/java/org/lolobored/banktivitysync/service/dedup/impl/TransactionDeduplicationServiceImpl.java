package org.lolobored.banktivitysync.service.dedup.impl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TransactionDeduplicationServiceImpl implements TransactionDeduplicationService {

  static final double DEFAULT_SIMILARITY_THRESHOLD = 0.85;

  private final Logger logger = LoggerFactory.getLogger(TransactionDeduplicationServiceImpl.class);
  private final JaroWinklerSimilarity jaroWinkler = new JaroWinklerSimilarity();
  private final BanktivityService banktivityService;

  public TransactionDeduplicationServiceImpl(BanktivityService banktivityService) {
    this.banktivityService = banktivityService;
  }

  @Override
  public List<Statement> dropKnown(
      List<Statement> statements, Map<String, Account> accountSettings, DedupReport report) {
    // a site can give one account's transactions in several statements
    Map<String, List<Transaction>> downloads = new HashMap<>();
    for (Statement statement : statements) {
      downloads
          .computeIfAbsent(statement.getAccountNumber(), a -> new ArrayList<>())
          .addAll(statement.getTransactions());
    }
    List<Statement> result = new ArrayList<>();
    for (Statement statement : statements) {
      String number = statement.getAccountNumber();
      result.add(dropKnown(statement, accountSettings.get(number), downloads.get(number), report));
    }
    return result;
  }

  private Statement dropKnown(
      Statement statement, Account account, List<Transaction> downloads, DedupReport report) {
    String banktivityAccount = account.getBanktivityAccount();
    int dateTolerance = TransactionDeduplicationService.dateTolerance(account);
    double similarityThreshold =
        account.getDescriptionSimilarity() != null
            ? account.getDescriptionSimilarity()
            : DEFAULT_SIMILARITY_THRESHOLD;

    Statement deduped = emptyCopy(statement);
    List<Transaction> transactions = statement.getTransactions();
    if (transactions.isEmpty()) return deduped;

    LocalDate from =
        transactions.stream().map(Transaction::getDate).min(LocalDate::compareTo).orElseThrow();
    LocalDate to =
        transactions.stream().map(Transaction::getDate).max(LocalDate::compareTo).orElseThrow();
    Set<BigDecimal> amounts =
        transactions.stream().map(Transaction::getAmount).collect(Collectors.toSet());

    // look further out than the matching, to warn about a same-amount entry nearby
    int window = Math.max(dateTolerance, DedupReport.SUSPECT_WINDOW_DAYS);
    LocalDate matchFrom = from.minusDays(dateTolerance);
    LocalDate matchTo = to.plusDays(dateTolerance);

    List<BanktivityEntry> entries;
    try {
      entries =
          banktivityService.findEntries(
              banktivityAccount, from.minusDays(window), to.plusDays(window), amounts);
    } catch (BanktivityException e) {
      DedupReport.AccountSection section =
          report.section(
              statement.getAccountNumber(),
              DedupReport.Mode.BANKTIVITY_UNREADABLE,
              banktivityAccount);
      section.error(e.getMessage());
      transactions.forEach(tx -> section.created(tx, null, null));
      logger.error(
          "Could not read Banktivity account [{}], not importing the {} transactions of [{}]: {}",
          banktivityAccount,
          transactions.size(),
          statement.getAccountNumber(),
          e.getMessage());
      transactions.forEach(deduped::addTransaction);
      return deduped;
    }

    List<BanktivityEntry> candidates = new ArrayList<>(entries);
    BanktivityEntry[] matchResults =
        match(transactions, candidates, dateTolerance, similarityThreshold);

    DedupReport.AccountSection section =
        report.section(
            statement.getAccountNumber(), DedupReport.Mode.BANKTIVITY, banktivityAccount);
    int skipped = 0;
    for (int i = 0; i < transactions.size(); i++) {
      Transaction tx = transactions.get(i);
      BanktivityEntry match = matchResults[i];
      if (match != null) {
        skipped++;
        logger.info(
            "Already in Banktivity [{}]: {} {} \"{}\" (matches {} \"{}\") — skipped",
            banktivityAccount,
            tx.getDate(),
            tx.getAmount(),
            tx.getLabel(),
            match.date(),
            match.matchLabel());
        section.matched(tx, match.date(), match.matchLabel());
        if (!match.cleared() && tx.getInvestment() == null) {
          String doubt = doubt(tx, match, downloads, entries, candidates, dateTolerance);
          if (doubt == null) {
            report.confirmed(new DedupReport.Confirmed(banktivityAccount, match, tx));
          } else {
            report.unsure(
                match.lineId(),
                match.date()
                    + " "
                    + match.amount().toPlainString()
                    + " "
                    + match.title()
                    + " ("
                    + banktivityAccount
                    + "): "
                    + doubt);
          }
        }
      } else {
        deduped.addTransaction(tx);
        BanktivityEntry suspect = suspect(tx, entries);
        if (suspect == null) section.created(tx, null, null);
        else section.created(tx, suspect.date(), warning(suspect, candidates));
      }
    }
    // candidates still in the list matched nothing
    for (BanktivityEntry left : candidates) {
      if (!left.date().isBefore(matchFrom) && !left.date().isAfter(matchTo)) {
        section.unmatchedInBanktivity(left);
      }
    }
    logger.info(
        "Banktivity dedup for [{}]: {} downloaded, {} already in Banktivity, {} new",
        statement.getAccountNumber(),
        transactions.size(),
        skipped,
        transactions.size() - skipped);
    return deduped;
  }

  /**
   * Why the match isn't sure enough to change the user's entry, or null. Nothing else with the same
   * amount may be near, be it another download, another uncleared entry, or one that no download
   * matched.
   *
   * @param downloads all those of the account, from every statement
   */
  private static String doubt(
      Transaction tx,
      BanktivityEntry match,
      List<Transaction> downloads,
      List<BanktivityEntry> entries,
      List<BanktivityEntry> unmatched,
      int dateTolerance) {
    if (!match.hasNoDetails()) return "it already has a memo or import record";
    if (tx.getLabel() == null || tx.getLabel().isBlank()) {
      return "the bank gives no description";
    }
    boolean otherDownload =
        downloads.stream()
            .filter(other -> other != tx)
            .filter(other -> other.getAmount().compareTo(match.amount()) == 0)
            .anyMatch(other -> isNear(other.getDate(), match.date(), dateTolerance));
    boolean otherEntry =
        entries.stream()
            .filter(other -> other != match)
            .filter(other -> other.amount().compareTo(tx.getAmount()) == 0)
            .filter(other -> isNear(other.date(), tx.getDate(), dateTolerance))
            .anyMatch(other -> !other.cleared() || unmatched.stream().anyMatch(u -> u == other));
    return otherDownload || otherEntry ? "another one nearby has the same amount" : null;
  }

  private static boolean isNear(LocalDate one, LocalDate other, int days) {
    return Math.abs(ChronoUnit.DAYS.between(one, other)) <= days;
  }

  /**
   * For a transaction about to be created, the nearest Banktivity entry with the same amount within
   * {@link DedupReport#SUSPECT_WINDOW_DAYS}, or null if there is none.
   */
  private static BanktivityEntry suspect(Transaction tx, List<BanktivityEntry> entries) {
    BanktivityEntry nearest = null;
    long nearestDiff = Long.MAX_VALUE;
    for (BanktivityEntry entry : entries) {
      if (entry.amount().compareTo(tx.getAmount()) != 0) continue;
      long diff = Math.abs(ChronoUnit.DAYS.between(tx.getDate(), entry.date()));
      if (diff <= DedupReport.SUSPECT_WINDOW_DAYS && diff < nearestDiff) {
        nearest = entry;
        nearestDiff = diff;
      }
    }
    return nearest;
  }

  private static String warning(BanktivityEntry suspect, List<BanktivityEntry> unmatched) {
    boolean free = unmatched.stream().anyMatch(e -> e == suspect);
    return "same amount in Banktivity on "
        + suspect.date()
        + ": \""
        + suspect.matchLabel()
        + "\""
        + (free ? "" : DedupReport.MATCHED_ELSEWHERE);
  }

  /**
   * Matches each transaction to at most one candidate; matched candidates are removed from {@code
   * candidates}. Returns the match for each transaction index, or null.
   */
  private BanktivityEntry[] match(
      List<Transaction> transactions,
      List<BanktivityEntry> candidates,
      int dateTolerance,
      double similarityThreshold) {
    BanktivityEntry[] matchResults = new BanktivityEntry[transactions.size()];

    // Pass 1: exact date + fuzzy description, for all transactions before any fuzzy-date match,
    // so a transaction whose date exactly matches is never taken by a date-shifted neighbour.
    assignBestPairs(transactions, candidates, matchResults, 0, similarityThreshold);

    // Pass 2: fuzzy date + fuzzy description for those still unmatched.
    assignBestPairs(transactions, candidates, matchResults, dateTolerance, similarityThreshold);
    return matchResults;
  }

  /**
   * Assigns pairs globally, best first: closest date, then most similar label, then oldest
   * transaction. Going transaction by transaction instead lets an early transaction take an entry
   * that is only "similar enough" (e.g. "360 SALARY BONUS" taking "360 INSURE BONUS") from the
   * transaction that matches it exactly. Matched candidates are removed from {@code candidates}.
   */
  private void assignBestPairs(
      List<Transaction> transactions,
      List<BanktivityEntry> candidates,
      BanktivityEntry[] matchResults,
      int dateTolerance,
      double similarityThreshold) {
    record Pair(int tx, BanktivityEntry candidate, long dateDiff, double score) {}
    List<Pair> pairs = new ArrayList<>();
    for (int i = 0; i < transactions.size(); i++) {
      if (matchResults[i] != null) continue;
      Transaction tx = transactions.get(i);
      for (BanktivityEntry h : candidates) {
        if (isNearDuplicate(tx, h, dateTolerance, similarityThreshold)) {
          long diff = Math.abs(ChronoUnit.DAYS.between(tx.getDate(), h.date()));
          pairs.add(new Pair(i, h, diff, labelScore(tx, h)));
        }
      }
    }
    pairs.sort(
        java.util.Comparator.comparingLong(Pair::dateDiff)
            .thenComparing(Pair::score, java.util.Comparator.reverseOrder())
            .thenComparing(p -> transactions.get(p.tx()).getDate()));
    java.util.Set<BanktivityEntry> taken =
        java.util.Collections.newSetFromMap(new IdentityHashMap<>());
    for (Pair p : pairs) {
      if (matchResults[p.tx()] != null || taken.contains(p.candidate())) continue;
      matchResults[p.tx()] = p.candidate();
      taken.add(p.candidate());
    }
    candidates.removeIf(taken::contains);
  }

  private Statement emptyCopy(Statement statement) {
    Statement copy = new Statement();
    copy.setCurrency(statement.getCurrency());
    copy.setAccountType(statement.getAccountType());
    copy.setAccountNumber(statement.getAccountNumber());
    return copy;
  }

  /**
   * Higher is more similar: identical labels, then substring, then Jaro-Winkler (0..1); a match on
   * an empty label scores 0.
   */
  double labelScore(Transaction tx, BanktivityEntry entry) {
    String normalizedNew = normalize(tx.getLabel());
    String normalizedHist = normalize(entry.matchLabel());
    if (normalizedNew.equals(normalizedHist)) return 3;
    if (normalizedNew.isEmpty() || normalizedHist.isEmpty()) return 0;
    if (normalizedNew.contains(normalizedHist) || normalizedHist.contains(normalizedNew)) return 2;
    return similarity(normalizedNew, normalizedHist);
  }

  boolean isNearDuplicate(
      Transaction tx, BanktivityEntry entry, int dateTolerance, double similarityThreshold) {

    if (tx.getAmount().compareTo(entry.amount()) != 0) return false;

    // two dividends can differ by their reference alone, which is far too similar for the rest
    if (tx.getInvestment() != null) {
      if (entry.rawDetails() == null || entry.rawDetails().isBlank()) {
        // entered by hand: it has no reference to compare
        return Math.abs(ChronoUnit.DAYS.between(tx.getDate(), entry.date())) <= dateTolerance;
      }
      return tx.getDate().equals(entry.date()) && tx.getLabel().equals(entry.rawDetails());
    }

    LocalDate txDate = tx.getDate();
    LocalDate histDate = entry.date();
    if (Math.abs(ChronoUnit.DAYS.between(txDate, histDate)) > dateTolerance) return false;

    String normalizedNew = normalize(tx.getLabel());
    String normalizedHist = normalize(entry.matchLabel());
    // Some lines come without a description (e.g. OCBC card cash rebates): amount and date alone
    // decide, and labelScore ranks such a match last.
    if (normalizedNew.isEmpty() || normalizedHist.isEmpty()) return true;

    if (normalizedNew.contains(normalizedHist) || normalizedHist.contains(normalizedNew))
      return true;

    return similarity(normalizedNew, normalizedHist) >= similarityThreshold;
  }

  /**
   * Jaro-Winkler on the labels as they are, or with their words sorted, whichever is higher: banks
   * sometimes change the order of the parts of a description (OCBC: "OTHR-Other 9876543210 to X"
   * became "OTHR-Other to X-9876543210").
   */
  private double similarity(String normalizedNew, String normalizedHist) {
    return Math.max(
        jaroWinkler.apply(normalizedNew, normalizedHist),
        jaroWinkler.apply(sortedWords(normalizedNew), sortedWords(normalizedHist)));
  }

  private static String sortedWords(String normalized) {
    return java.util.Arrays.stream(normalized.split(" ")).sorted().collect(Collectors.joining(" "));
  }

  String normalize(String label) {
    if (label == null) return "";
    return label.toLowerCase().replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
  }
}
