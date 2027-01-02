package org.lolobored.banktivitysync.service.prices;

import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Writes scraped prices into Banktivity's price history. */
public class PriceSyncService {

  private static final Logger logger = LoggerFactory.getLogger(PriceSyncService.class);

  static final String OPEN_PROMPT =
      "Banktivity is open — quit it and press Enter to sync prices, or type s to skip: ";

  /** Relative difference below which prices are equal: Banktivity stores them as binary floats. */
  private static final BigDecimal ROUNDING = new BigDecimal("1e-9");

  private final BanktivityService reader;
  private final BanktivityWriter writer;
  private final PendingPrices pending;
  private final BufferedReader stdin;

  /**
   * @param stdin where the answer is read when Banktivity is open; nothing else may be reading it
   *     during {@link #sync}
   */
  public PriceSyncService(
      BanktivityService reader,
      BanktivityWriter writer,
      PendingPrices pending,
      BufferedReader stdin) {
    this.reader = reader;
    this.writer = writer;
    this.pending = pending;
    this.stdin = stdin;
  }

  /**
   * Adds the prices to the pending file without writing to Banktivity, so that they aren't lost if
   * the program stops before {@link #sync}.
   */
  public void keep(List<FundPrice> prices) {
    save(merged(pending.load(), prices));
  }

  /**
   * What {@link #preview} found.
   *
   * @param problems conflicting prices, and what couldn't be read
   */
  public record Preview(List<PriceChange> changes, List<String> problems) {}

  /**
   * What {@link #sync} would do with the pending prices and the new ones. Reads only, and leaves
   * the pending file as it is.
   */
  public Preview preview(List<FundPrice> prices) {
    List<String> problems = new ArrayList<>(conflictProblems(prices));
    List<PendingPrice> older = List.of();
    try {
      older = pending.peek().stream().filter(Predicate.not(inConflict(prices))).toList();
    } catch (BanktivityException e) {
      problems.add(e.getMessage());
    }
    List<PriceChange> changes = new ArrayList<>();
    merged(older, prices).forEach((symbol, byDate) -> changes.addAll(compare(symbol, byDate)));
    changes.stream()
        .filter(change -> change.readFailure() != null)
        .map(change -> readProblem(change.symbol(), change.readFailure()))
        .distinct()
        .forEach(problems::add);
    return new Preview(changes, problems);
  }

  /** The symbols given two different prices for one day, which {@link #sync} doesn't write. */
  private static List<String> conflictProblems(List<FundPrice> prices) {
    return conflicts(prices).entrySet().stream()
        .map(conflict ->
            "Two different prices for ["
                + conflict.getKey().symbol()
                + "] on "
                + conflict.getKey().date()
                + ": "
                + conflict.getValue().stream()
                    .map(BigDecimal::toPlainString)
                    .collect(Collectors.joining(" and "))
                + " — neither is written")
        .toList();
  }

  /**
   * Imports the pending prices and the new ones, one CLI call per symbol, leaving out those equal
   * to the security's latest price at their date. When Banktivity is open, asks to quit it; prices
   * that can't be imported stay in the pending file. Two different new prices for one symbol and
   * day are reported, and neither is written, nor is an older pending one, which stays pending.
   */
  public SyncSummary sync(List<FundPrice> prices) {
    List<String> problems = new ArrayList<>(conflictProblems(prices));
    problems.forEach(logger::error);
    List<PendingPrice> older = pending.load();
    // in the file until they are written: the program may be stopped in the middle
    save(merged(older, prices));

    Predicate<PendingPrice> withheld = inConflict(prices);
    List<PendingPrice> stillPending = new ArrayList<>(older.stream().filter(withheld).toList());
    Map<String, Map<LocalDate, BigDecimal>> bySymbol =
        merged(older.stream().filter(withheld.negate()).toList(), prices);

    int imported = 0;
    int updated = 0;
    int unchanged = 0;
    boolean skipped = false;
    for (Map.Entry<String, Map<LocalDate, BigDecimal>> entry : bySymbol.entrySet()) {
      String symbol = entry.getKey();
      Map<LocalDate, BigDecimal> changed = new TreeMap<>();
      compare(symbol, entry.getValue()).stream()
          .filter(change -> !change.unchanged())
          .forEach(change -> changed.put(change.date(), change.price()));
      int same = entry.getValue().size() - changed.size();
      unchanged += same;
      if (changed.isEmpty()) {
        logger.info("Banktivity [{}]: price unchanged, nothing to write", symbol);
        continue;
      }
      Attempt attempt =
          skipped ? Attempt.SKIPPED : importAskingToCloseBanktivity(symbol, changed, problems);
      if (attempt.result() == null) {
        skipped = skipped || attempt.userSkipped();
        changed.forEach((date, price) -> stillPending.add(new PendingPrice(symbol, date, price)));
        continue;
      }
      imported += attempt.result().imported();
      updated += attempt.result().updated();
      unchanged += attempt.result().skipped();
      logger.info(
          "Banktivity [{}]: {} imported, {} updated, {} unchanged",
          symbol,
          attempt.result().imported(),
          attempt.result().updated(),
          same + attempt.result().skipped());
    }
    boolean saved = true;
    try {
      pending.save(stillPending);
    } catch (BanktivityException e) {
      // the prices written so far still have to be counted
      logger.error(e.getMessage());
      problems.add(e.getMessage());
      saved = false;
    }
    if (saved && !stillPending.isEmpty()) {
      logger.warn(
          "{} prices not written to Banktivity — kept in [{}] for the next run",
          stillPending.size(),
          pending.file());
    }
    return new SyncSummary(imported, updated, unchanged, stillPending.size(), problems, saved);
  }

  /** By symbol and date; a newly read price replaces a pending one for the same date. */
  private Map<String, Map<LocalDate, BigDecimal>> merged(
      List<PendingPrice> older, List<FundPrice> prices) {
    Map<String, Map<LocalDate, BigDecimal>> bySymbol = new LinkedHashMap<>();
    for (PendingPrice p : older) {
      bySymbol.computeIfAbsent(p.symbol(), k -> new TreeMap<>()).put(p.date(), p.price());
    }
    Set<Day> conflicting = conflicts(prices).keySet();
    for (FundPrice p : prices) {
      if (conflicting.stream().anyMatch(day -> day.is(p.symbol(), p.date()))) continue;
      bySymbol.computeIfAbsent(p.symbol(), k -> new TreeMap<>()).put(p.date(), p.price());
    }
    return bySymbol;
  }

  /** A symbol, as first spelled, on a day. */
  private record Day(String symbol, LocalDate date) {
    /** Banktivity finds a symbol whatever its case. */
    boolean is(String otherSymbol, LocalDate otherDate) {
      return symbol.equalsIgnoreCase(otherSymbol) && date.equals(otherDate);
    }
  }

  /** The pending prices for a day that the new prices disagree on. */
  private static Predicate<PendingPrice> inConflict(List<FundPrice> prices) {
    Set<Day> conflicting = conflicts(prices).keySet();
    return p -> conflicting.stream().anyMatch(day -> day.is(p.symbol(), p.date()));
  }

  /** The days given more than one price, with those prices. */
  private static Map<Day, Set<BigDecimal>> conflicts(List<FundPrice> prices) {
    Map<Day, Set<BigDecimal>> byDay = new LinkedHashMap<>();
    for (FundPrice p : prices) {
      Day day =
          byDay.keySet().stream()
              .filter(d -> d.is(p.symbol(), p.date()))
              .findFirst()
              .orElseGet(() -> new Day(p.symbol(), p.date()));
      // 1.5 and 1.50 are the same price
      byDay.computeIfAbsent(day, k -> new TreeSet<>()).add(p.price());
    }
    byDay.values().removeIf(values -> values.size() < 2);
    return byDay;
  }

  /** Doesn't fail: the prices can still be written into Banktivity. */
  private void save(Map<String, Map<LocalDate, BigDecimal>> bySymbol) {
    List<PendingPrice> all = new ArrayList<>();
    bySymbol.forEach((symbol, prices) ->
        prices.forEach((date, price) -> all.add(new PendingPrice(symbol, date, price))));
    try {
      pending.save(all);
    } catch (BanktivityException e) {
      logger.warn(e.getMessage());
    }
  }

  /**
   * Compares each price with the one before it, in Banktivity or earlier in {@code prices}. All of
   * them are changes when Banktivity's can't be read: a repeated price is better than a lost one.
   */
  private List<PriceChange> compare(String symbol, Map<LocalDate, BigDecimal> prices) {
    List<PriceChange> changes = new ArrayList<>();
    StoredPrice previous = null;
    try {
      for (Map.Entry<LocalDate, BigDecimal> entry : new TreeMap<>(prices).entrySet()) {
        LocalDate date = entry.getKey();
        BigDecimal price = entry.getValue();
        Optional<StoredPrice> stored = reader.latestPrice(symbol, date);
        // on the same date the price about to be written replaces Banktivity's
        if (stored.isPresent()
            && (previous == null || stored.get().date().isAfter(previous.date()))) {
          previous = stored.get();
        }
        boolean unchanged = previous != null && samePrice(previous.price(), price);
        changes.add(
            new PriceChange(
                symbol, date, stored.map(StoredPrice::price).orElse(null), price, unchanged));
        if (!unchanged) previous = new StoredPrice(date, price);
      }
      return changes;
    } catch (RuntimeException e) {
      String failure = e.getMessage() != null ? e.getMessage() : e.toString();
      logger.warn(readProblem(symbol, failure));
      return prices.entrySet().stream()
          .map(p -> new PriceChange(symbol, p.getKey(), null, p.getValue(), false, failure))
          .toList();
    }
  }

  private static String readProblem(String symbol, String failure) {
    return "Could not read the latest price of [" + symbol + "], it counts as changed: " + failure;
  }

  private static boolean samePrice(BigDecimal a, BigDecimal b) {
    return a.subtract(b).abs().compareTo(a.abs().max(b.abs()).multiply(ROUNDING)) <= 0;
  }

  /** An import's result, or null with whether the user chose to skip the sync. */
  private record Attempt(ImportResult result, boolean userSkipped) {
    static final Attempt SKIPPED = new Attempt(null, true);
    static final Attempt FAILED = new Attempt(null, false);
  }

  private Attempt importAskingToCloseBanktivity(
      String symbol, Map<LocalDate, BigDecimal> prices, List<String> problems) {
    while (true) {
      try {
        return new Attempt(writer.importPrices(symbol, prices), false);
      } catch (BanktivityException e) {
        if (!BanktivityWriter.isVaultOpen(e)) {
          String problem = "Could not import prices for [" + symbol + "]: " + e.getMessage();
          logger.error(problem);
          // an interrupted run is one problem, not one for each symbol
          if (!WriteGuard.INTERRUPTED.equals(e.getMessage())) problems.add(problem);
          return Attempt.FAILED;
        }
        if (!userWantsToRetry()) {
          return Attempt.SKIPPED;
        }
      }
    }
  }

  private boolean userWantsToRetry() {
    System.out.println();
    System.out.print(">>> " + OPEN_PROMPT);
    System.out.flush();
    try {
      String answer = stdin.readLine();
      return answer != null && !answer.trim().equalsIgnoreCase("s");
    } catch (IOException e) {
      return false;
    }
  }
}
