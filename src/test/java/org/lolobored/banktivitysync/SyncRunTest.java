package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;

class SyncRunTest {

  private final AtomicBoolean interrupted = new AtomicBoolean();
  private final List<String> ran = new ArrayList<>();

  @Test
  void transactionsAreWrittenBeforePrices() {
    assertThat(SyncRun.write(interrupted::get, step("transactions"), step("prices"))).isTrue();

    assertThat(ran).containsExactly("transactions", "prices");
  }

  @Test
  void pricesAreWrittenWhenTheTransactionsFail() {
    SyncRun.Step failing =
        () -> {
          throw new IllegalStateException("refused");
        };

    assertThat(SyncRun.write(interrupted::get, failing, step("prices"))).isFalse();
    assertThat(SyncRun.write(interrupted::get, () -> false, step("prices"))).isFalse();

    assertThat(ran).containsExactly("prices", "prices");
  }

  @Test
  void failingPricesMakeTheRunFail() {
    SyncRun.Step failing =
        () -> {
          throw new IllegalStateException("refused");
        };

    assertThat(SyncRun.write(interrupted::get, step("transactions"), failing)).isFalse();

    assertThat(ran).containsExactly("transactions");
  }

  @Test
  void nothingIsWrittenOnceInterrupted() {
    interrupted.set(true);

    assertThat(SyncRun.write(interrupted::get, step("transactions"), step("prices"))).isFalse();

    assertThat(ran).isEmpty();
  }

  @Test
  void pricesAreNotWrittenWhenInterruptedDuringTheTransactions() {
    assertThat(SyncRun.write(interrupted::get, interruptedDuring("transactions"), step("prices")))
        .isFalse();

    assertThat(ran).containsExactly("transactions");
  }

  @Test
  void aRunInterruptedDuringThePricesIsNoSuccess() {
    assertThat(SyncRun.write(interrupted::get, step("transactions"), interruptedDuring("prices")))
        .isFalse();
  }

  @Test
  void theSummaryHasOneLineForEachKindAndEachProblem() {
    SyncRun.Summary summary = new SyncRun.Summary();
    summary.transactions(12, 0, 1);
    summary.prices(new SyncSummary(3, 1, 4, 2, List.of("two prices for [exmpl]"), true));
    summary.problem("uob: down");

    assertThat(summary.results())
        .containsExactly(
            "Transactions: 12 created, 1 failed",
            "Prices: 3 imported, 1 updated, 4 unchanged, 2 pending");
    assertThat(summary.problems()).containsExactly("two prices for [exmpl]", "uob: down");
  }

  @Test
  void theSummaryLeavesOutWhatWasNotWritten() {
    assertThat(new SyncRun.Summary().results()).isEmpty();
  }

  @Test
  void aStepThatThrowsIsAProblemOfTheSummary() {
    SyncRun.Summary summary = new SyncRun.Summary();
    SyncRun.Step recorded =
        summary.recording(
            "Prices",
            () -> {
              throw new IllegalStateException("disk full");
            });

    assertThatThrownBy(recorded::run).hasMessage("disk full");

    assertThat(summary.problems()).containsExactly("Prices: disk full");
  }

  private SyncRun.Step step(String name) {
    return () -> ran.add(name);
  }

  private SyncRun.Step interruptedDuring(String name) {
    return () -> {
      interrupted.set(true);
      return ran.add(name);
    };
  }

  @Test
  void theSummarySaysHowManyEntriesWereMatched() {
    SyncRun.Summary summary = new SyncRun.Summary();

    summary.transactions(2, 1, 0);

    assertThat(summary.results()).containsExactly("Transactions: 2 created, 1 matched, 0 failed");
  }
}
