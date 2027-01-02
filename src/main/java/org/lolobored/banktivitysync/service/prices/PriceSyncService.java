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
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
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
    save(merged(prices));
  }

  /**
   * Imports the pending prices and the new ones, one CLI call per symbol, leaving out those equal
   * to the security's latest price at their date. When Banktivity is open, asks to quit it; prices
   * that can't be imported stay in the pending file. Two different new prices for one symbol and
   * day are reported, and neither is written.
   */
  public SyncSummary sync(List<FundPrice> prices) {
    conflicts(prices)
        .forEach((day, values) ->
            logger.error(
                "Two different prices for [{}] on {}: {} — neither is written",
                day.symbol(),
                day.date(),
                values.stream()
                    .map(BigDecimal::toPlainString)
                    .collect(Collectors.joining(" and "))));
    Map<String, Map<LocalDate, BigDecimal>> bySymbol = merged(prices);
    // in the file until they are written: the program may be stopped in the middle
    save(bySymbol);

    int imported = 0;
    int updated = 0;
    int unchanged = 0;
    boolean skipped = false;
    List<PendingPrice> stillPending = new ArrayList<>();
    for (Map.Entry<String, Map<LocalDate, BigDecimal>> entry : bySymbol.entrySet()) {
      String symbol = entry.getKey();
      Map<LocalDate, BigDecimal> changed = changedPrices(symbol, entry.getValue());
      int same = entry.getValue().size() - changed.size();
      unchanged += same;
      if (changed.isEmpty()) {
        logger.info("Banktivity [{}]: price unchanged, nothing to write", symbol);
        continue;
      }
      Attempt attempt = skipped ? Attempt.SKIPPED : importAskingToCloseBanktivity(symbol, changed);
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
    pending.save(stillPending);
    if (!stillPending.isEmpty()) {
      logger.warn(
          "{} prices not written to Banktivity — kept in [{}] for the next run",
          stillPending.size(),
          pending.file());
    }
    return new SyncSummary(imported, updated, unchanged, stillPending.size());
  }

  /** By symbol and date; a newly read price replaces a pending one for the same date. */
  private Map<String, Map<LocalDate, BigDecimal>> merged(List<FundPrice> prices) {
    Map<String, Map<LocalDate, BigDecimal>> bySymbol = new LinkedHashMap<>();
    for (PendingPrice p : pending.load()) {
      bySymbol.computeIfAbsent(p.symbol(), k -> new TreeMap<>()).put(p.date(), p.price());
    }
    Set<Day> conflicting = conflicts(prices).keySet();
    for (FundPrice p : prices) {
      if (conflicting.stream().anyMatch(day -> day.isOf(p))) continue;
      bySymbol.computeIfAbsent(p.symbol(), k -> new TreeMap<>()).put(p.date(), p.price());
    }
    return bySymbol;
  }

  /** A symbol, as first spelled, on a day. */
  private record Day(String symbol, LocalDate date) {
    /** Banktivity finds a symbol whatever its case. */
    boolean isOf(FundPrice price) {
      return symbol.equalsIgnoreCase(price.symbol()) && date.equals(price.date());
    }
  }

  /** The days given more than one price, with those prices. */
  private static Map<Day, Set<BigDecimal>> conflicts(List<FundPrice> prices) {
    Map<Day, Set<BigDecimal>> byDay = new LinkedHashMap<>();
    for (FundPrice p : prices) {
      Day day =
          byDay.keySet().stream()
              .filter(d -> d.isOf(p))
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
   * The prices that differ from the one before them, in Banktivity or earlier in {@code prices}.
   * All of them when Banktivity's can't be read: a repeated price is better than a lost one.
   */
  private Map<LocalDate, BigDecimal> changedPrices(
      String symbol, Map<LocalDate, BigDecimal> prices) {
    Map<LocalDate, BigDecimal> changed = new TreeMap<>();
    StoredPrice previous = null;
    try {
      for (Map.Entry<LocalDate, BigDecimal> entry : new TreeMap<>(prices).entrySet()) {
        LocalDate date = entry.getKey();
        Optional<StoredPrice> stored = reader.latestPrice(symbol, date);
        // on the same date the price about to be written replaces Banktivity's
        if (stored.isPresent()
            && (previous == null || stored.get().date().isAfter(previous.date()))) {
          previous = stored.get();
        }
        if (previous == null || !samePrice(previous.price(), entry.getValue())) {
          changed.put(date, entry.getValue());
          previous = new StoredPrice(date, entry.getValue());
        }
      }
      return changed;
    } catch (RuntimeException e) {
      logger.warn(
          "Could not read the latest price of [{}], writing it even if unchanged: {}",
          symbol,
          e.getMessage());
      return prices;
    }
  }

  private static boolean samePrice(BigDecimal a, BigDecimal b) {
    return a.subtract(b).abs().compareTo(a.abs().max(b.abs()).multiply(ROUNDING)) <= 0;
  }

  /** An import's result, or null with whether the user chose to skip the sync. */
  private record Attempt(ImportResult result, boolean userSkipped) {
    static final Attempt SKIPPED = new Attempt(null, true);
    static final Attempt FAILED = new Attempt(null, false);
  }

  private Attempt importAskingToCloseBanktivity(String symbol, Map<LocalDate, BigDecimal> prices) {
    while (true) {
      try {
        return new Attempt(writer.importPrices(symbol, prices), false);
      } catch (BanktivityException e) {
        if (!BanktivityWriter.isVaultOpen(e)) {
          logger.error("Could not import prices for [{}]: {}", symbol, e.getMessage());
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
