package org.lolobored.bankstatements.service.dedup.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;
import org.lolobored.bankstatements.model.BanktivityEntry;
import org.lolobored.bankstatements.model.HistoricalTransaction;
import org.lolobored.bankstatements.model.Statement;
import org.lolobored.bankstatements.model.Transaction;
import org.lolobored.bankstatements.model.config.Account;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.dedup.DedupReport;
import org.lolobored.bankstatements.service.dedup.TransactionDeduplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class TransactionDeduplicationServiceImpl implements TransactionDeduplicationService {

  static final int DEFAULT_DATE_TOLERANCE = 5;
  static final double DEFAULT_SIMILARITY_THRESHOLD = 0.85;

  private final Logger logger = LoggerFactory.getLogger(TransactionDeduplicationServiceImpl.class);
  private final ObjectMapper objectMapper = new ObjectMapper();
  private final JaroWinklerSimilarity jaroWinkler = new JaroWinklerSimilarity();
  private final BanktivityService banktivityService;

  public TransactionDeduplicationServiceImpl(BanktivityService banktivityService) {
    this.banktivityService = banktivityService;
  }

  @Override
  public List<Statement> deduplicateAndUpdate(
      List<Statement> statements,
      File historyDir,
      Map<String, Account> accountSettings,
      DedupReport report) {

    historyDir.mkdirs();
    List<Statement> result = new ArrayList<>();

    for (Statement statement : statements) {
      String accountNumber = statement.getAccountNumber();
      Account accountConfig = accountSettings.get(accountNumber);

      boolean dedupEnabled = accountConfig != null && Boolean.TRUE.equals(accountConfig.getDedup());
      if (!dedupEnabled) {
        Statement passthrough = emptyCopy(statement);
        statement.getTransactions().forEach(passthrough::addTransaction);
        if (report != null) {
          DedupReport.AccountSection section =
              report.section(accountNumber, DedupReport.Mode.OFF, null);
          statement.getTransactions().forEach(tx -> section.created(tx, null));
        }
        result.add(passthrough);
        continue;
      }

      int dateTolerance =
          accountConfig.getDateTolerance() != null
              ? accountConfig.getDateTolerance()
              : DEFAULT_DATE_TOLERANCE;
      double similarityThreshold =
          accountConfig.getDescriptionSimilarity() != null
              ? accountConfig.getDescriptionSimilarity()
              : DEFAULT_SIMILARITY_THRESHOLD;

      if (accountConfig.getBanktivityAccount() != null
          && !accountConfig.getBanktivityAccount().isBlank()) {
        result.add(
            deduplicateAgainstBanktivity(
                statement,
                accountConfig.getBanktivityAccount(),
                dateTolerance,
                similarityThreshold,
                report));
        continue;
      }

      // Mutable so matched entries are consumed and cannot match a second transaction
      List<HistoricalTransaction> previousHistory =
          new ArrayList<>(loadHistory(historyDir, accountNumber));

      Statement deduped = emptyCopy(statement);

      List<Transaction> transactions = statement.getTransactions();
      HistoricalTransaction[] matchResults =
          match(transactions, previousHistory, dateTolerance, similarityThreshold);

      DedupReport.AccountSection section =
          report != null ? report.section(accountNumber, DedupReport.Mode.HISTORY, null) : null;
      List<HistoricalTransaction> currentHistory = new ArrayList<>();
      for (int i = 0; i < transactions.size(); i++) {
        Transaction tx = transactions.get(i);
        HistoricalTransaction match = matchResults[i];
        if (match != null) {
          logger.info(
              "Near-duplicate for account [{}]: {} {} \"{}\" — using original version",
              accountNumber,
              tx.getDate(),
              tx.getAmount(),
              tx.getLabel());
          currentHistory.add(match);
          deduped.addTransaction(toTransaction(match));
          if (section != null)
            section.matched(tx, LocalDate.parse(match.getDate()), match.getOriginalLabel());
        } else {
          currentHistory.add(toHistorical(tx));
          deduped.addTransaction(tx);
          if (section != null) section.created(tx, null);
        }
      }

      saveHistory(historyDir, accountNumber, currentHistory);
      result.add(deduped);
    }

    return result;
  }

  /**
   * Drops every downloaded transaction that is already in the Banktivity account. Nothing is
   * written: Banktivity itself is the history. If Banktivity cannot be read, every transaction is
   * kept (Banktivity's own import check still catches exact repeats).
   */
  private Statement deduplicateAgainstBanktivity(
      Statement statement,
      String banktivityAccount,
      int dateTolerance,
      double similarityThreshold,
      DedupReport report) {

    Statement deduped = emptyCopy(statement);
    List<Transaction> transactions = statement.getTransactions();
    if (transactions.isEmpty()) return deduped;

    LocalDate from =
        transactions.stream().map(Transaction::getDate).min(LocalDate::compareTo).orElseThrow();
    LocalDate to =
        transactions.stream().map(Transaction::getDate).max(LocalDate::compareTo).orElseThrow();
    Set<BigDecimal> amounts =
        transactions.stream().map(Transaction::getAmount).collect(Collectors.toSet());

    // with a report, look further out so new transactions can be checked for a same-amount
    // entry nearby that the matching did not accept
    int window =
        report != null ? Math.max(dateTolerance, DedupReport.SUSPECT_WINDOW_DAYS) : dateTolerance;
    LocalDate matchFrom = from.minusDays(dateTolerance);
    LocalDate matchTo = to.plusDays(dateTolerance);

    List<BanktivityEntry> entries;
    try {
      entries =
          banktivityService.findEntries(
              banktivityAccount, from.minusDays(window), to.plusDays(window), amounts);
    } catch (BanktivityException e) {
      if (report != null) {
        DedupReport.AccountSection section =
            report.section(
                statement.getAccountNumber(),
                DedupReport.Mode.BANKTIVITY_UNREADABLE,
                banktivityAccount);
        section.error(e.getMessage());
        transactions.forEach(tx -> section.created(tx, null));
      }
      logger.error(
          "Could not read Banktivity account [{}], keeping all {} transactions of [{}]: {}",
          banktivityAccount,
          transactions.size(),
          statement.getAccountNumber(),
          e.getMessage());
      transactions.forEach(deduped::addTransaction);
      return deduped;
    }

    List<HistoricalTransaction> candidates = new ArrayList<>();
    Map<HistoricalTransaction, BanktivityEntry> entryOf = new IdentityHashMap<>();
    for (BanktivityEntry entry : entries) {
      HistoricalTransaction candidate =
          new HistoricalTransaction(
              entry.date().toString(),
              entry.amount().toPlainString(),
              normalize(entry.matchLabel()),
              null,
              entry.matchLabel(),
              null,
              null,
              null);
      candidates.add(candidate);
      entryOf.put(candidate, entry);
    }

    HistoricalTransaction[] matchResults =
        match(transactions, candidates, dateTolerance, similarityThreshold);

    DedupReport.AccountSection section =
        report != null
            ? report.section(
                statement.getAccountNumber(), DedupReport.Mode.BANKTIVITY, banktivityAccount)
            : null;
    int skipped = 0;
    for (int i = 0; i < transactions.size(); i++) {
      Transaction tx = transactions.get(i);
      HistoricalTransaction match = matchResults[i];
      if (match != null) {
        skipped++;
        logger.info(
            "Already in Banktivity [{}]: {} {} \"{}\" (matches {} \"{}\") — skipped",
            banktivityAccount,
            tx.getDate(),
            tx.getAmount(),
            tx.getLabel(),
            match.getDate(),
            match.getOriginalLabel());
        if (section != null)
          section.matched(tx, LocalDate.parse(match.getDate()), match.getOriginalLabel());
      } else {
        deduped.addTransaction(tx);
        if (section != null) section.created(tx, suspectWarning(tx, entries, candidates, entryOf));
      }
    }
    if (section != null) {
      // candidates still in the list matched nothing
      for (HistoricalTransaction left : candidates) {
        BanktivityEntry entry = entryOf.get(left);
        if (!entry.date().isBefore(matchFrom) && !entry.date().isAfter(matchTo))
          section.unmatchedInBanktivity(entry);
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
   * For a transaction about to be created, describes the nearest Banktivity entry with the same
   * amount within {@link DedupReport#SUSPECT_WINDOW_DAYS}, or returns null if there is none.
   */
  private String suspectWarning(
      Transaction tx,
      List<BanktivityEntry> entries,
      List<HistoricalTransaction> unmatched,
      Map<HistoricalTransaction, BanktivityEntry> entryOf) {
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
    if (nearest == null) return null;
    BanktivityEntry found = nearest;
    boolean free = unmatched.stream().anyMatch(h -> entryOf.get(h) == found);
    return "same amount in Banktivity on "
        + nearest.date()
        + ": \""
        + nearest.matchLabel()
        + "\""
        + (free ? "" : " (matched to another downloaded transaction)");
  }

  /**
   * Matches each transaction to at most one candidate; matched candidates are removed from {@code
   * candidates}. Returns the match for each transaction index, or null.
   */
  private HistoricalTransaction[] match(
      List<Transaction> transactions,
      List<HistoricalTransaction> candidates,
      int dateTolerance,
      double similarityThreshold) {
    HistoricalTransaction[] matchResults = new HistoricalTransaction[transactions.size()];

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
      List<HistoricalTransaction> candidates,
      HistoricalTransaction[] matchResults,
      int dateTolerance,
      double similarityThreshold) {
    record Pair(int tx, HistoricalTransaction candidate, long dateDiff, double score) {}
    List<Pair> pairs = new ArrayList<>();
    for (int i = 0; i < transactions.size(); i++) {
      if (matchResults[i] != null) continue;
      Transaction tx = transactions.get(i);
      for (HistoricalTransaction h : candidates) {
        if (isNearDuplicate(tx, h, dateTolerance, similarityThreshold)) {
          long diff = Math.abs(ChronoUnit.DAYS.between(tx.getDate(), LocalDate.parse(h.getDate())));
          pairs.add(new Pair(i, h, diff, labelScore(tx, h)));
        }
      }
    }
    pairs.sort(
        java.util.Comparator.comparingLong(Pair::dateDiff)
            .thenComparing(Pair::score, java.util.Comparator.reverseOrder())
            .thenComparing(p -> transactions.get(p.tx()).getDate()));
    java.util.Set<HistoricalTransaction> taken =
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
  double labelScore(Transaction tx, HistoricalTransaction historical) {
    String normalizedNew = normalize(tx.getLabel());
    String normalizedHist =
        historical.getNormalizedLabel() != null ? historical.getNormalizedLabel() : "";
    if (normalizedNew.equals(normalizedHist)) return 3;
    if (normalizedNew.isEmpty() || normalizedHist.isEmpty()) return 0;
    if (normalizedNew.contains(normalizedHist) || normalizedHist.contains(normalizedNew)) return 2;
    return similarity(normalizedNew, normalizedHist);
  }

  boolean isNearDuplicate(
      Transaction tx,
      HistoricalTransaction historical,
      int dateTolerance,
      double similarityThreshold) {

    if (tx.getAmount().compareTo(new BigDecimal(historical.getAmount())) != 0) return false;

    LocalDate txDate = tx.getDate();
    LocalDate histDate = LocalDate.parse(historical.getDate());
    if (Math.abs(ChronoUnit.DAYS.between(txDate, histDate)) > dateTolerance) return false;

    String normalizedNew = normalize(tx.getLabel());
    String normalizedHist =
        historical.getNormalizedLabel() != null ? historical.getNormalizedLabel() : "";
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

  private HistoricalTransaction toHistorical(Transaction tx) {
    return new HistoricalTransaction(
        tx.getDate().toString(),
        tx.getAmount().toPlainString(),
        normalize(tx.getLabel()),
        LocalDate.now().toString(),
        tx.getLabel(),
        tx.getType(),
        tx.getAdditionalInformation(),
        tx.getReference());
  }

  private Transaction toTransaction(HistoricalTransaction h) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.parse(h.getDate()));
    tx.setAmount(new BigDecimal(h.getAmount()));
    tx.setLabel(h.getOriginalLabel() != null ? h.getOriginalLabel() : h.getNormalizedLabel());
    tx.setType(h.getType() != null ? h.getType() : Transaction.DEBIT_TYPE);
    tx.setAdditionalInformation(h.getAdditionalInformation());
    tx.setReference(h.getReference());
    return tx;
  }

  private List<HistoricalTransaction> loadHistory(File historyDir, String accountNumber) {
    File file = historyFile(historyDir, accountNumber);
    if (!file.exists()) return new ArrayList<>();
    try {
      return objectMapper.readValue(file, new TypeReference<List<HistoricalTransaction>>() {});
    } catch (IOException e) {
      logger.warn(
          "Could not read history for account [{}], starting fresh: {}",
          accountNumber,
          e.getMessage());
      return new ArrayList<>();
    }
  }

  private void saveHistory(
      File historyDir, String accountNumber, List<HistoricalTransaction> history) {
    try {
      objectMapper
          .writerWithDefaultPrettyPrinter()
          .writeValue(historyFile(historyDir, accountNumber), history);
    } catch (IOException e) {
      logger.error("Could not save history for account [{}]: {}", accountNumber, e.getMessage());
    }
  }

  private File historyFile(File historyDir, String accountNumber) {
    String safeName = accountNumber.replaceAll("[^a-zA-Z0-9_\\-]", "_");
    return new File(historyDir, safeName + ".json");
  }
}
