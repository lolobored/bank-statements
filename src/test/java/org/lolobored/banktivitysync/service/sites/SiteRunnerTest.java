package org.lolobored.banktivitysync.service.sites;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteRunner.Outcome;
import org.lolobored.banktivitysync.service.sites.SiteRunner.Task;

class SiteRunnerTest {

  private static final FundPrice PRICE =
      new FundPrice("exmpl", "Example Income Fund", BigDecimal.ONE, LocalDate.of(2027, 1, 1));

  @Test
  void sitesRunAtTheSameTimeAndResultsKeepTheConfigOrder() throws Exception {
    // The first site only ends after the second: impossible one after the other
    CountDownLatch secondDone = new CountDownLatch(1);
    Task first =
        new Task(
            "ocbc",
            () -> {
              assertThat(secondDone.await(5, TimeUnit.SECONDS)).isTrue();
              return result("A");
            });
    Task second =
        new Task(
            "uob",
            () -> {
              secondDone.countDown();
              return result("B");
            });

    Outcome outcome = SiteRunner.run(List.of(first, second), false);

    assertThat(outcome.problems()).isEmpty();
    assertThat(outcome.statements())
        .extracting(Statement::getAccountNumber)
        .containsExactly("A", "B");
  }

  @Test
  void sequentialRunsOneSiteAtATime() throws Exception {
    AtomicInteger running = new AtomicInteger();
    AtomicInteger max = new AtomicInteger();
    Task task =
        new Task(
            "uob",
            () -> {
              max.accumulateAndGet(running.incrementAndGet(), Math::max);
              Thread.sleep(50);
              running.decrementAndGet();
              return result("A");
            });

    SiteRunner.run(List.of(task, task, task), true);

    assertThat(max).hasValue(1);
  }

  @Test
  void aFailingSiteKeepsTheResultsOfTheOthers() throws Exception {
    Task noMessage =
        new Task(
            "amex",
            () -> {
              throw new IllegalStateException();
            });

    Outcome outcome =
        SiteRunner.run(
            List.of(failing("ocbc", "Access Denied"), noMessage, task("uob", result("B"))), false);

    assertThat(outcome.problems())
        .containsExactly("ocbc: Access Denied", "amex: IllegalStateException");
    assertThat(outcome.statements()).extracting(Statement::getAccountNumber).containsExactly("B");
    assertThat(outcome.allFailed()).isFalse();
  }

  @Test
  void aPartialResultKeepsItsProblems() throws Exception {
    var outcome =
        SiteRunner.run(
            List.of(
                task(
                    "ocbc", new SiteResult(List.of(), List.of(PRICE), List.of("no transactions")))),
            false);

    assertThat(outcome.prices()).containsExactly(PRICE);
    assertThat(outcome.problems()).containsExactly("ocbc: no transactions");
    assertThat(outcome.allFailed()).isFalse();
  }

  @Test
  void theDividendsOfAllSitesAreKept() throws Exception {
    PolicyDividend first = dividend("1");
    PolicyDividend second = dividend("2");

    Outcome outcome =
        SiteRunner.run(
            List.of(
                task("a", new SiteResult(List.of(), List.of(), List.of(first), List.of())),
                task("uob", result("B")),
                task("b", new SiteResult(List.of(), List.of(), List.of(second), List.of()))),
            false);

    assertThat(outcome.dividends()).containsExactly(first, second);
  }

  @Test
  void theFundTransactionsOfAllSitesAreKept() throws Exception {
    PolicyTrade first = trade("1");
    PolicyTrade second = trade("2");

    Outcome outcome =
        SiteRunner.run(
            List.of(
                task("a", transactions(List.of(first), Map.of("Policy", List.of("one")))),
                task("b", transactions(List.of(second), Map.of("Policy", List.of("two"))))),
            false);

    assertThat(outcome.trades()).containsExactly(first, second);
    assertThat(outcome.toCheck()).containsExactly(Map.entry("Policy", List.of("one", "two")));
  }

  private static SiteResult transactions(
      List<PolicyTrade> trades, Map<String, List<String>> toCheck) {
    return new SiteResult(List.of(), List.of(), List.of(), trades, toCheck, List.of());
  }

  private static PolicyTrade trade(String amount) {
    return new PolicyTrade(
        "Policy",
        PolicyTrade.Kind.FEE,
        "Policy Fee",
        "EXIN",
        LocalDate.of(2026, 12, 14),
        new BigDecimal(amount),
        BigDecimal.ONE,
        new BigDecimal(amount),
        5);
  }

  private static PolicyDividend dividend(String amount) {
    return new PolicyDividend(
        "0123456789",
        "life insurance",
        "glsif",
        new BigDecimal(amount),
        "SGD",
        LocalDate.of(2026, 12, 21));
  }

  @Test
  void allFailedWhenEverySiteThrew() throws Exception {
    Outcome outcome =
        SiteRunner.run(List.of(failing("ocbc", "down"), failing("uob", "down")), false);

    assertThat(outcome.allFailed()).isTrue();
  }

  @Test
  void threadIsNamedAfterTheSite() throws Exception {
    Task task = new Task("great eastern", () -> result(Thread.currentThread().getName()));

    assertThat(SiteRunner.run(List.of(task), false).statements().get(0).getAccountNumber())
        .isEqualTo("great eastern");
  }

  @Test
  void noSiteIsAnEmptyOutcomeThatDidNotFail() throws Exception {
    Outcome outcome = SiteRunner.run(List.of(), false);

    assertThat(outcome.statements()).isEmpty();
    assertThat(outcome.prices()).isEmpty();
    assertThat(outcome.problems()).isEmpty();
    assertThat(outcome.allFailed()).isFalse();
  }

  private static Task task(String site, SiteResult result) {
    return new Task(site, () -> result);
  }

  private static Task failing(String site, String message) {
    return new Task(
        site,
        () -> {
          throw new IllegalStateException(message);
        });
  }

  private static SiteResult result(String accountNumber) {
    Statement statement = new Statement();
    statement.setAccountNumber(accountNumber);
    return new SiteResult(List.of(statement), List.of(), List.of());
  }
}
