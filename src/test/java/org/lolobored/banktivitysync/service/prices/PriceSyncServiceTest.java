package org.lolobored.banktivitysync.service.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PriceSyncServiceTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
  private static final String OPEN =
      "exit code 1: Banktivity is currently open. Please close Banktivity before making changes";

  @TempDir Path dir;

  /** Answers import calls from a queue of results and failures, recording each call. */
  static class ScriptedBanktivity {
    final Deque<Object> answers = new ArrayDeque<>();
    final List<String> symbols = new ArrayList<>();
    final List<String> imports = new ArrayList<>();
    final Map<String, TreeMap<LocalDate, String>> history = new HashMap<>();
    RuntimeException readFailure;

    void stored(String symbol, LocalDate date, String closePrice) {
      history.computeIfAbsent(symbol, k -> new TreeMap<>()).put(date, closePrice);
    }

    Optional<StoredPrice> latestPrice(String symbol, LocalDate date) {
      if (readFailure != null) {
        throw readFailure;
      }
      return Optional.ofNullable(history.getOrDefault(symbol, new TreeMap<>()).floorEntry(date))
          .map(e -> new StoredPrice(e.getKey(), new BigDecimal(e.getValue())));
    }

    ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices) {
      symbols.add(symbol);
      imports.add(
          new TreeMap<>(prices)
              .entrySet().stream()
                  .map(e -> e.getKey() + "=" + e.getValue().stripTrailingZeros().toPlainString())
                  .collect(Collectors.joining(", ")));
      Object answer = answers.isEmpty() ? new ImportResult(1, 0, 0) : answers.poll();
      if (answer instanceof RuntimeException e) {
        throw e;
      }
      return (ImportResult) answer;
    }
  }

  private final ScriptedBanktivity runner = new ScriptedBanktivity();
  private final BanktivityService reader = mock(BanktivityService.class);
  private final BanktivityWriter writer = mock(BanktivityWriter.class);
  private PendingPrices pending;

  @BeforeEach
  void script() {
    when(reader.latestPrice(any(), any()))
        .thenAnswer(i -> runner.latestPrice(i.getArgument(0), i.getArgument(1)));
    when(writer.importPrices(any(), any()))
        .thenAnswer(i -> runner.importPrices(i.getArgument(0), i.getArgument(1)));
  }

  private PriceSyncService service(String stdin) {
    pending = new PendingPrices(dir.resolve("pending-prices.json"));
    return new PriceSyncService(
        reader, writer, pending, new BufferedReader(new StringReader(stdin)));
  }

  private static FundPrice price(String symbol, String price) {
    return new FundPrice(symbol, "Example Fund", new BigDecimal(price), DAY);
  }

  // --- sync ---

  @Test
  void importsOneCallPerSymbol() {
    runner.answers.add(new ImportResult(1, 0, 0));
    runner.answers.add(new ImportResult(0, 0, 1));

    SyncSummary summary =
        service("").sync(List.of(price("d05.si", "62.17"), price("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("d05.si", "rdfl");
    assertThat(runner.imports.get(1)).isEqualTo("2026-12-30=0.933");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 1, 0));
  }

  @Test
  void countsPricesUpdatedSinceAnEarlierRun() {
    runner.answers.add(new ImportResult(0, 1, 0));
    runner.answers.add(new ImportResult(0, 0, 1));

    SyncSummary summary =
        service("").sync(List.of(price("d05.si", "62.40"), price("rdfl", "0.933")));

    assertThat(summary).isEqualTo(new SyncSummary(0, 1, 1, 0));
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void priceEqualToTheLatestEarlierOneIsNotWritten() {
    // as Banktivity stores 61.63
    runner.stored("d05.si", DAY.minusDays(3), "61.629999999999995");

    SyncSummary summary =
        service("").sync(List.of(price("d05.si", "61.6300"), price("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 1, 0));
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void smallPriceChangeIsWritten() {
    runner.stored("rdfl", DAY.minusDays(1), "0.933");

    service("").sync(List.of(price("rdfl", "0.9331")));

    assertThat(runner.imports).containsExactly("2026-12-30=0.9331");
  }

  @Test
  void priceBackToYesterdaysReplacesTheOneOfAnEarlierRun() {
    runner.stored("rdfl", DAY.minusDays(1), "0.933");
    runner.stored("rdfl", DAY, "0.940");

    service("").sync(List.of(price("rdfl", "0.933")));

    assertThat(runner.imports).containsExactly("2026-12-30=0.933");
  }

  @Test
  void pendingPricesAreComparedWithTheOneBefore() {
    runner.stored("rdfl", DAY.minusDays(4), "0.920");
    PriceSyncService service = service("");
    pending.save(
        List.of(
            new PendingPrice("rdfl", DAY.minusDays(3), new BigDecimal("0.920")),
            new PendingPrice("rdfl", DAY.minusDays(2), new BigDecimal("0.924")),
            new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));

    SyncSummary summary = service.sync(List.of(price("rdfl", "0.920")));

    assertThat(runner.imports).containsExactly("2026-12-28=0.924, 2026-12-30=0.92");
    assertThat(summary.unchanged()).isEqualTo(2);
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void unreadableHistoryStillImports() {
    runner.readFailure = new BanktivityException("exit code 1: cannot read");

    SyncSummary summary = service("").sync(List.of(price("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 0, 0));
  }

  @Test
  void mergesPendingFirstNewPriceWins() {
    PriceSyncService service = service("");
    pending.save(
        List.of(
            new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924")),
            new PendingPrice("rdfl", DAY, new BigDecimal("0.900"))));

    service.sync(List.of(price("rdfl", "0.934")));

    assertThat(runner.imports).containsExactly("2026-12-29=0.924, 2026-12-30=0.934");
  }

  @Test
  void openVaultPromptsThenRetries() {
    runner.answers.add(new BanktivityException(OPEN));

    SyncSummary summary = service("\n").sync(List.of(price("rdfl", "0.933")));

    assertThat(runner.symbols).containsExactly("rdfl", "rdfl");
    assertThat(summary.imported()).isEqualTo(1);
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void skipAnswerKeepsPricesPending() {
    runner.answers.add(new BanktivityException(OPEN));

    SyncSummary summary =
        service("s\n").sync(List.of(price("rdfl", "0.933"), price("d05.si", "62.17")));

    // after skipping, the other symbol is not tried either
    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(summary.pending()).isEqualTo(2);
    assertThat(pending.load())
        .containsExactlyInAnyOrder(
            new PendingPrice("rdfl", DAY, new BigDecimal("0.933")),
            new PendingPrice("d05.si", DAY, new BigDecimal("62.17")));
  }

  @Test
  void endOfInputKeepsPricesPending() {
    runner.answers.add(new BanktivityException(OPEN));

    SyncSummary summary = service("").sync(List.of(price("rdfl", "0.933")));

    assertThat(summary.pending()).isEqualTo(1);
    assertThat(pending.load()).hasSize(1);
  }

  @Test
  void otherCliErrorKeepsPricesPending() {
    runner.answers.add(new BanktivityException("exit code 1: Security not found: rdfl"));

    SyncSummary summary =
        service("").sync(List.of(price("rdfl", "0.933"), price("d05.si", "62.17")));

    assertThat(runner.symbols).containsExactly("rdfl", "d05.si");
    assertThat(summary.imported()).isEqualTo(1);
    assertThat(summary.pending()).isEqualTo(1);
    assertThat(pending.load())
        .containsExactly(new PendingPrice("rdfl", DAY, new BigDecimal("0.933")));
  }

  @Test
  void successClearsPendingFile() {
    PriceSyncService service = service("");
    pending.save(List.of(new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));

    service.sync(List.of());

    assertThat(runner.symbols).containsExactly("rdfl");
    assertThat(dir.resolve("pending-prices.json")).doesNotExist();
  }

  @Test
  void aFundHeldInTwoAccountsIsImportedOnce() {
    SyncSummary summary = service("").sync(List.of(price("rdfl", "0.933"), price("rdfl", "0.933")));

    assertThat(runner.imports).containsExactly("2026-12-30=0.933");
    assertThat(summary).isEqualTo(new SyncSummary(1, 0, 0, 0));
  }

  @Test
  void pricesAreInThePendingFileWhileTheyAreBeingWritten() {
    PriceSyncService service = service("");
    List<PendingPrice> whileWriting = new ArrayList<>();
    doAnswer(
            i -> {
              whileWriting.addAll(pending.load());
              return new ImportResult(1, 0, 0);
            })
        .when(writer)
        .importPrices(any(), any());

    service.sync(List.of(price("rdfl", "0.933")));

    assertThat(whileWriting)
        .containsExactly(new PendingPrice("rdfl", DAY, new BigDecimal("0.933")));
    assertThat(pending.load()).isEmpty();
  }

  @Test
  void keptPricesAddToThePendingOnesWithoutWriting() {
    PriceSyncService service = service("");
    pending.save(List.of(new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));

    service.keep(List.of(price("rdfl", "0.933")));

    assertThat(pending.load())
        .containsExactly(
            new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924")),
            new PendingPrice("rdfl", DAY, new BigDecimal("0.933")));
    assertThat(runner.symbols).isEmpty();
  }

  @Test
  void pricesRefusedBecauseTheRunWasInterruptedStayPending() {
    WriteGuard guard = new WriteGuard();
    guard.stop();
    doAnswer(i -> guard.write(() -> new ImportResult(1, 0, 0)))
        .when(writer)
        .importPrices(any(), any());

    SyncSummary summary =
        service("").sync(List.of(price("rdfl", "0.933"), price("d05.si", "62.17")));

    assertThat(summary).isEqualTo(new SyncSummary(0, 0, 0, 2));
    assertThat(pending.load())
        .containsExactly(
            new PendingPrice("rdfl", DAY, new BigDecimal("0.933")),
            new PendingPrice("d05.si", DAY, new BigDecimal("62.17")));
  }

  @Test
  void whenKeepingFailsTheSyncStillHasTheOlderAndTheNewPrices() {
    Path file = dir.resolve("pending-prices.json");
    new PendingPrices(file)
        .save(List.of(new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));
    AtomicBoolean failed = new AtomicBoolean();
    PendingPrices failingOnce =
        new PendingPrices(
            file,
            (target, rows) -> {
              if (!failed.getAndSet(true)) {
                Files.writeString(target, "[{");
                throw new IOException("disk full");
              }
              new ObjectMapper().writeValue(target.toFile(), rows);
            });
    PriceSyncService service =
        new PriceSyncService(reader, writer, failingOnce, new BufferedReader(new StringReader("")));

    service.keep(List.of(price("rdfl", "0.933")));
    service.sync(List.of(price("rdfl", "0.933")));

    assertThat(failed).isTrue();
    assertThat(runner.imports).containsExactly("2026-12-29=0.924, 2026-12-30=0.933");
  }

  @Test
  void twoDifferentPricesForOneDayAreNeitherWrittenNorKept(CapturedOutput output) {
    PriceSyncService service = service("");
    List<FundPrice> prices =
        List.of(price("rdfl", "0.933"), price("d05.si", "62.17"), price("RDFL", "0.940"));

    service.keep(prices);
    assertThat(pending.load()).extracting(PendingPrice::symbol).containsExactly("d05.si");
    SyncSummary summary = service.sync(prices);

    assertThat(runner.symbols).containsExactly("d05.si");
    assertThat(summary.imported()).isEqualTo(1);
    assertThat(summary.pending()).isZero();
    assertThat(pending.load()).isEmpty();
    assertThat(output).containsOnlyOnce("Two different prices for [rdfl] on 2026-12-30");
    assertThat(output).contains("0.933", "0.940");
  }

  @Test
  void theSamePriceWrittenDifferentlyIsNotAConflict(CapturedOutput output) {
    service("").sync(List.of(price("rdfl", "0.933"), price("rdfl", "0.9330")));

    assertThat(runner.imports).containsExactly("2026-12-30=0.933");
    assertThat(output).doesNotContain("Two different prices");
  }

  @Test
  void anOlderPendingPriceStaysPendingDuringAConflict() {
    PriceSyncService service = service("");
    PendingPrice older = new PendingPrice("rdfl", DAY, new BigDecimal("0.900"));
    PendingPrice dayBefore = new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"));
    pending.save(List.of(dayBefore, older));
    List<FundPrice> prices = List.of(price("RDFL", "0.933"), price("RDFL", "0.940"));

    service.keep(prices);
    SyncSummary summary = service.sync(prices);

    assertThat(runner.imports).containsExactly("2026-12-29=0.924");
    assertThat(pending.load()).containsExactly(older);
    assertThat(summary.pending()).isEqualTo(1);
  }

  @Test
  void conflictsAndRefusedPricesAreProblemsOfTheSummary() {
    runner.answers.add(new BanktivityException("exit code 1: Security not found: d05.si"));
    List<FundPrice> prices =
        List.of(price("rdfl", "0.933"), price("rdfl", "0.940"), price("d05.si", "62.17"));

    SyncSummary summary = service("").sync(prices);

    assertThat(summary.problems())
        .containsExactly(
            "Two different prices for [rdfl] on 2026-12-30: 0.933 and 0.940 — neither is written",
            "Could not import prices for [d05.si]: exit code 1: Security not found: d05.si");
    assertThat(service("").preview(prices).problems()).contains(summary.problems().get(0));
  }

  @Test
  void whatWasWrittenIsCountedWhenThePendingFileCannotBeSavedAtTheEnd() {
    AtomicBoolean written = new AtomicBoolean();
    Path file = dir.resolve("pending-prices.json");
    PendingPrices failingAtTheEnd =
        new PendingPrices(
            file,
            (target, rows) -> {
              if (written.get()) throw new IOException("disk full");
              new ObjectMapper().writeValue(target.toFile(), rows);
            });
    doAnswer(
            i -> {
              if (written.getAndSet(true)) throw new BanktivityException("refused");
              return new ImportResult(1, 0, 0);
            })
        .when(writer)
        .importPrices(any(), any());
    PriceSyncService service =
        new PriceSyncService(
            reader, writer, failingAtTheEnd, new BufferedReader(new StringReader("")));

    SyncSummary summary = service.sync(List.of(price("rdfl", "0.933"), price("d05.si", "62.17")));

    assertThat(summary.imported()).isEqualTo(1);
    assertThat(summary.pending()).isEqualTo(1);
    assertThat(summary.pendingSaved()).isFalse();
    assertThat(summary.problems()).anyMatch(p -> p.contains("disk full"));
  }

  // --- preview ---

  /** A preview never writes. */
  private void failOnAnyWrite() {
    doAnswer(i -> fail("The preview called the writer: " + i.getMethod().getName()))
        .when(writer)
        .importPrices(any(), any());
  }

  @Test
  void previewComparesNewAndPendingPricesWithBanktivity() throws Exception {
    failOnAnyWrite();
    runner.stored("rdfl", DAY.minusDays(4), "0.920");
    runner.stored("d05.si", DAY.minusDays(1), "62.17");
    PriceSyncService service = service("");
    pending.save(List.of(new PendingPrice("rdfl", DAY.minusDays(1), new BigDecimal("0.924"))));
    String before = Files.readString(pending.file());

    List<PriceChange> changes =
        service
            .preview(
                List.of(price("rdfl", "0.933"), price("d05.si", "62.17"), price("glex", "1.5")))
            .changes();

    assertThat(changes)
        .containsExactly(
            change("rdfl", DAY.minusDays(1), "0.920", "0.924", false),
            change("rdfl", DAY, "0.920", "0.933", false),
            change("d05.si", DAY, "62.17", "62.17", true),
            change("glex", DAY, null, "1.5", false));
    assertThat(pending.file()).hasContent(before);
    verifyNoInteractions(writer);
  }

  @Test
  void previewLeavesOutTheDaysWithAConflict() {
    PriceSyncService service = service("");
    pending.save(List.of(new PendingPrice("rdfl", DAY, new BigDecimal("0.900"))));

    assertThat(service.preview(List.of(price("rdfl", "0.933"), price("rdfl", "0.940"))).changes())
        .isEmpty();
  }

  @Test
  void previewOfAPriceThatCannotBeComparedIsAChange() {
    runner.readFailure = new BanktivityException("exit code 1: cannot read");

    PriceSyncService.Preview preview = service("").preview(List.of(price("rdfl", "0.933")));

    assertThat(preview.changes())
        .containsExactly(
            new PriceChange(
                "rdfl", DAY, null, new BigDecimal("0.933"), false, "exit code 1: cannot read"));
    assertThat(preview.problems())
        .containsExactly(
            "Could not read the latest price of [rdfl], it counts as changed: exit code 1: cannot"
                + " read");
  }

  @Test
  void previewLeavesAnUnreadablePendingFileWhereItIs() throws Exception {
    PriceSyncService service = service("");
    Files.writeString(pending.file(), "{not json");

    PriceSyncService.Preview preview = service.preview(List.of(price("rdfl", "0.933")));

    assertThat(preview.changes()).hasSize(1);
    assertThat(preview.problems()).singleElement().asString().contains("pending-prices.json");

    assertThat(pending.file()).hasContent("{not json");
    assertThat(dir.toFile().list()).containsExactly("pending-prices.json");
  }

  private static PriceChange change(
      String symbol, LocalDate date, String before, String price, boolean unchanged) {
    return new PriceChange(
        symbol,
        date,
        before == null ? null : new BigDecimal(before),
        new BigDecimal(price),
        unchanged);
  }
}
