package org.lolobored.bankstatements.service.dedup.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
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
      List<Statement> statements, File historyDir, Map<String, Account> accountSettings) {

    historyDir.mkdirs();
    List<Statement> result = new ArrayList<>();

    for (Statement statement : statements) {
      String accountNumber = statement.getAccountNumber();
      Account accountConfig = accountSettings.get(accountNumber);

      boolean dedupEnabled = accountConfig != null && Boolean.TRUE.equals(accountConfig.getDedup());
      if (!dedupEnabled) {
        Statement passthrough = emptyCopy(statement);
        statement.getTransactions().forEach(passthrough::addTransaction);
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
                similarityThreshold));
        continue;
      }

      // Mutable so matched entries are consumed and cannot match a second transaction
      List<HistoricalTransaction> previousHistory =
          new ArrayList<>(loadHistory(historyDir, accountNumber));

      Statement deduped = emptyCopy(statement);

      List<Transaction> transactions = statement.getTransactions();
      HistoricalTransaction[] matchResults =
          match(transactions, previousHistory, dateTolerance, similarityThreshold);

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
        } else {
          currentHistory.add(toHistorical(tx));
          deduped.addTransaction(tx);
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
      double similarityThreshold) {

    Statement deduped = emptyCopy(statement);
    List<Transaction> transactions = statement.getTransactions();
    if (transactions.isEmpty()) return deduped;

    LocalDate from =
        transactions.stream().map(Transaction::getDate).min(LocalDate::compareTo).orElseThrow();
    LocalDate to =
        transactions.stream().map(Transaction::getDate).max(LocalDate::compareTo).orElseThrow();
    Set<BigDecimal> amounts =
        transactions.stream().map(Transaction::getAmount).collect(Collectors.toSet());

    List<BanktivityEntry> entries;
    try {
      entries =
          banktivityService.findEntries(
              banktivityAccount,
              from.minusDays(dateTolerance),
              to.plusDays(dateTolerance),
              amounts);
    } catch (BanktivityException e) {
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
    for (BanktivityEntry entry : entries) {
      candidates.add(
          new HistoricalTransaction(
              entry.date().toString(),
              entry.amount().toPlainString(),
              normalize(entry.matchLabel()),
              null,
              entry.matchLabel(),
              null,
              null,
              null));
    }

    HistoricalTransaction[] matchResults =
        match(transactions, candidates, dateTolerance, similarityThreshold);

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
      } else {
        deduped.addTransaction(tx);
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
   * Matches each transaction to at most one candidate; matched candidates are removed from {@code
   * candidates}. Returns the match for each transaction index, or null.
   */
  private HistoricalTransaction[] match(
      List<Transaction> transactions,
      List<HistoricalTransaction> candidates,
      int dateTolerance,
      double similarityThreshold) {
    HistoricalTransaction[] matchResults = new HistoricalTransaction[transactions.size()];

    // Pass 1: exact date + fuzzy description across all transactions first, so that a
    // transaction whose date exactly matches history is never stolen by an earlier-in-CSV
    // newer transaction via the fuzzy pass.
    for (int i = 0; i < transactions.size(); i++) {
      matchResults[i] = findAndConsume(candidates, transactions.get(i), 0, similarityThreshold);
    }

    // Pass 2: fuzzy date + fuzzy description only for those with no exact match.
    // Iterate oldest-first (reverse of the newest-first CSV order) so that an older
    // unmatched transaction gets first pick of nearby history entries over a newer one.
    for (int i = transactions.size() - 1; i >= 0; i--) {
      if (matchResults[i] == null) {
        matchResults[i] =
            findAndConsumeClosest(
                candidates, transactions.get(i), dateTolerance, similarityThreshold);
      }
    }
    return matchResults;
  }

  private Statement emptyCopy(Statement statement) {
    Statement copy = new Statement();
    copy.setCurrency(statement.getCurrency());
    copy.setAccountType(statement.getAccountType());
    copy.setAccountNumber(statement.getAccountNumber());
    return copy;
  }

  private HistoricalTransaction findAndConsumeClosest(
      List<HistoricalTransaction> history,
      Transaction tx,
      int dateTolerance,
      double similarityThreshold) {
    HistoricalTransaction best = null;
    long bestDiff = Long.MAX_VALUE;
    double bestScore = -1;
    for (HistoricalTransaction h : history) {
      if (isNearDuplicate(tx, h, dateTolerance, similarityThreshold)) {
        long diff = Math.abs(ChronoUnit.DAYS.between(tx.getDate(), LocalDate.parse(h.getDate())));
        double score = labelScore(tx, h);
        // closest date first; on a tie, the most similar label
        if (diff < bestDiff || (diff == bestDiff && score > bestScore)) {
          bestDiff = diff;
          bestScore = score;
          best = h;
        }
      }
    }
    if (best != null) history.remove(best);
    return best;
  }

  private HistoricalTransaction findAndConsume(
      List<HistoricalTransaction> history,
      Transaction tx,
      int dateTolerance,
      double similarityThreshold) {
    // Take the most similar label, not the first acceptable one: two same-amount, same-day
    // entries with similar labels (e.g. "360 SALARY BONUS" / "360 INVEST BONUS") must each
    // keep their own twin.
    HistoricalTransaction best = null;
    double bestScore = -1;
    for (HistoricalTransaction h : history) {
      if (isNearDuplicate(tx, h, dateTolerance, similarityThreshold)) {
        double score = labelScore(tx, h);
        if (score > bestScore) {
          bestScore = score;
          best = h;
        }
      }
    }
    if (best != null) history.remove(best);
    return best;
  }

  /** Higher is more similar: identical labels, then substring, then Jaro-Winkler (0..1). */
  double labelScore(Transaction tx, HistoricalTransaction historical) {
    String normalizedNew = normalize(tx.getLabel());
    String normalizedHist =
        historical.getNormalizedLabel() != null ? historical.getNormalizedLabel() : "";
    if (normalizedNew.equals(normalizedHist)) return 3;
    if (normalizedNew.contains(normalizedHist) || normalizedHist.contains(normalizedNew)) return 2;
    return jaroWinkler.apply(normalizedNew, normalizedHist);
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
    String normalizedHist = historical.getNormalizedLabel();
    // an empty label would be a substring of everything
    if (normalizedNew.isEmpty() || normalizedHist == null || normalizedHist.isEmpty()) return false;

    if (normalizedNew.contains(normalizedHist) || normalizedHist.contains(normalizedNew))
      return true;

    return jaroWinkler.apply(normalizedNew, normalizedHist) >= similarityThreshold;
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
