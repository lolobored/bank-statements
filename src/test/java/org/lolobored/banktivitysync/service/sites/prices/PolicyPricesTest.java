package org.lolobored.banktivitysync.service.sites.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.dividends.DividendRow;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionRow;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionTable;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTransactions;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PolicyPricesTest {

  private static final Wanted PRICES = new Wanted(false, true);

  @TempDir Path folder;

  @Test
  void everyAccountWithFundsIsReadAsAPolicy() throws Exception {
    Site site =
        ConfigReader.read(
                """
                {"great eastern": {"accounts": [
                    {"id": "111", "type": "investment", "funds": {"Example Growth": "exgr"}},
                    {"id": "222"},
                    {"id": "333", "type": "investment",
                     "funds": {"Example Bond": "exbd", "Example Cash": "excs"}}]}}
                """)
            .get(0);
    List<String> read = new ArrayList<>();

    SiteResult result =
        read(
            site,
            policy -> {
              read.add(policy);
              return List.of(
                  new FundRow("EXAMPLE GROWTH", new BigDecimal("1.5")),
                  new FundRow("Example  Bond", new BigDecimal("2")));
            });

    assertThat(read).containsExactly("111", "333");
    assertThat(result.prices())
        .containsExactly(
            new FundPrice("exgr", "Example Growth", new BigDecimal("1.5"), LocalDate.now()),
            new FundPrice("exbd", "Example Bond", new BigDecimal("2"), LocalDate.now()));
    assertThat(result.problems()).singleElement().asString().contains("[Example Cash]");
    assertThat(result.statements()).isEmpty();
  }

  private final AtomicBoolean stopped = new AtomicBoolean();
  private final List<String> pages = new ArrayList<>();
  private final List<String> opened = new ArrayList<>();

  private SiteResult read(Site site, PolicyPrices.PolicyFunds policies) throws Exception {
    return read(site, PRICES, policies, null);
  }

  private SiteResult read(
      Site site,
      Wanted wanted,
      PolicyPrices.PolicyFunds policies,
      Supplier<List<DividendRow>> dividends)
      throws Exception {
    return read(site, wanted, policies, dividends, null);
  }

  private SiteResult read(
      Site site,
      Wanted wanted,
      PolicyPrices.PolicyFunds policies,
      Supplier<List<DividendRow>> dividends,
      Function<Account, PolicyTransactions> transactions)
      throws Exception {
    return PolicyPrices.read(
        site,
        wanted,
        policy -> {
          opened.add(policy);
          return policies.read(policy);
        },
        dividends,
        transactions,
        stopped::get,
        () -> pages.add(opened.get(opened.size() - 1)));
  }

  /** Two policies, whose numbers no message may show. */
  private static Site twoPolicies() throws Exception {
    return ConfigReader.read(
            """
            {"great eastern": {"accounts": [
                {"id": "P-11", "type": "investment", "funds": {"Example Bond": "exbd"}},
                {"id": "P-22", "type": "investment", "funds": {"Example Growth": "exgr"}}]}}
            """)
        .get(0);
  }

  private static List<FundRow> growth() {
    return List.of(new FundRow("Example Growth", new BigDecimal("1.5")));
  }

  @Test
  void aPolicyThatCannotBeOpenedKeepsThePricesOfTheOthers(CapturedOutput output) throws Exception {
    SiteResult result =
        read(
            twoPolicies(),
            policy -> {
              if (policy.equals("P-11")) throw new TimeoutException("no link to P-11 or p11");
              return growth();
            });

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("exgr");
    assertThat(result.problems())
        .singleElement()
        .asString()
        .startsWith("an investment account with [Example Bond] could not be read: no link to ***")
        .doesNotContain("P-11", "p11");
    assertThat(pages).containsExactly("P-11");
    assertThat(output).doesNotContain("P-11", "P-22", "p11");
  }

  @Test
  void theSiteFailsOnlyWhenNoPolicyCouldBeRead() {
    assertThatThrownBy(() ->
            read(
                twoPolicies(),
                policy -> {
                  throw new TimeoutException("no link to " + policy);
                }))
        .hasMessageContaining("with [Example Bond] could not be read")
        .hasMessageContaining("with [Example Growth] could not be read")
        .satisfies(e -> {
          StringWriter text = new StringWriter();
          e.printStackTrace(new PrintWriter(text));
          assertThat(text.toString()).doesNotContain("P-11", "P-22");
        });
    assertThat(pages).containsExactly("P-11", "P-22");
  }

  @Test
  void aPolicyThatWasReadWithoutItsFundIsNoFailure() throws Exception {
    SiteResult result =
        read(
            twoPolicies(),
            policy -> {
              if (policy.equals("P-22")) throw new TimeoutException("down");
              return growth();
            });

    assertThat(result.prices()).isEmpty();
    assertThat(result.problems()).hasSize(2);
  }

  @Test
  void anInterruptionIsNotAProblemOfThePolicy() throws Exception {
    Site site = twoPolicies();
    InterruptedException interruption = new InterruptedException();
    assertThatThrownBy(() ->
            read(
                site,
                policy -> {
                  throw interruption;
                }))
        .isSameAs(interruption);

    // Ctrl-C closes the browsers, which is all the page sees
    TimeoutException closed = new TimeoutException("closed");
    assertThatThrownBy(() ->
            read(
                site,
                policy -> {
                  stopped.set(true);
                  throw closed;
                }))
        .isSameAs(closed);

    assertThat(opened).containsExactly("P-11", "P-11");
    assertThat(pages).isEmpty();
  }

  @Test
  void aRunningSiteStopsWithItsBrowserOrItsThread() throws Exception {
    OpenBrowsers browsers = mock(OpenBrowsers.class);
    WebDriver driver = mock(WebDriver.class, withSettings().extraInterfaces(TakesScreenshot.class));
    when(((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE))
        .thenReturn(Files.writeString(folder.resolve("shot"), "png").toFile());
    var arguments = new DefaultApplicationArguments("--screenshots=" + folder);
    PolicyPrices.PolicyFunds failing =
        policy -> {
          throw new IllegalStateException("down");
        };

    assertThatThrownBy(() ->
            PolicyPrices.read(
                twoPolicies(), PRICES, failing, null, null, driver, browsers, arguments))
        .hasMessageContaining("could not be read: down");
    assertThat(folder.toFile().list()).anyMatch(name -> name.startsWith("error-great eastern-"));

    when(browsers.isClosing()).thenReturn(true);
    assertThatThrownBy(() ->
            PolicyPrices.read(
                twoPolicies(), PRICES, failing, null, null, driver, browsers, arguments))
        .hasMessage("down");

    when(browsers.isClosing()).thenReturn(false);
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() ->
              PolicyPrices.read(
                  twoPolicies(), PRICES, failing, null, null, driver, browsers, arguments))
          .hasMessage("down");
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }

  /** Only the second one's dividends are wanted. */
  private static Site policyWithDividends() throws Exception {
    Site site = twoPolicies();
    site.getAccounts().get(1).setBanktivityAccount("life insurance");
    return site;
  }

  private static List<FundRow> bondAndGrowth() {
    return List.of(
        new FundRow("Example Bond", new BigDecimal("2")),
        new FundRow("Example Growth", new BigDecimal("1.5")));
  }

  /** The dividends of the policy opened last. */
  private List<DividendRow> dividendsOfTheOpenPolicy() {
    assertThat(opened).last().isEqualTo("P-22");
    return List.of(
        new DividendRow("Example Growth", "1%DIRECT CREDIT", "50.25 SGD21 Dec 2026"),
        new DividendRow("Example Growth", "1%DIRECT CREDIT", "pending"));
  }

  private static final PolicyDividend DIVIDEND =
      new PolicyDividend(
          "P-22",
          "life insurance",
          "exgr",
          new BigDecimal("50.25"),
          "SGD",
          LocalDate.of(2026, 12, 21));

  @Test
  void dividendsAreReadForPoliciesWithABanktivityAccount(CapturedOutput output) throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, true),
            policy -> bondAndGrowth(),
            this::dividendsOfTheOpenPolicy);

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("exbd", "exgr");
    assertThat(result.dividends()).containsExactly(DIVIDEND);
    assertThat(result.problems()).singleElement().asString().contains("[pending]");
    assertThat(output).doesNotContain("P-11", "P-22");
  }

  @Test
  void dividendsAreNotReadWhenOnlyPricesAreWanted() throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            PRICES,
            policy -> bondAndGrowth(),
            () -> {
              throw new AssertionError("dividends were read");
            });

    assertThat(result.prices()).hasSize(2);
    assertThat(result.dividends()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void dividendsThatCannotBeReadKeepThePrices(CapturedOutput output) throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, true),
            policy -> bondAndGrowth(),
            () -> {
              throw new IllegalStateException("no table for P-22");
            });

    assertThat(result.prices()).hasSize(2);
    assertThat(result.dividends()).isEmpty();
    assertThat(result.problems())
        .containsExactly(
            "the dividends of investment account [life insurance] could not be read: no table for"
                + " ***");
    assertThat(pages).containsExactly("P-22");
    assertThat(output).doesNotContain("P-11", "P-22");
  }

  @Test
  void withoutPricesOnlyPoliciesWithDividendsAreOpened() throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, false),
            // the policy's fund isn't among them, which only matters for prices
            policy -> List.of(new FundRow("Another Fund", BigDecimal.ONE)),
            this::dividendsOfTheOpenPolicy);

    assertThat(opened).containsExactly("P-22");
    assertThat(result.prices()).isEmpty();
    assertThat(result.dividends()).containsExactly(DIVIDEND);
    assertThat(result.problems()).singleElement().asString().contains("[pending]");
  }

  @Test
  void theSiteFailsWhenOnlyDividendsAreWantedAndNoneCouldBeRead() {
    assertThatThrownBy(() ->
            read(
                policyWithDividends(),
                new Wanted(true, false),
                policy -> bondAndGrowth(),
                () -> {
                  throw new IllegalStateException("no table");
                }))
        .hasMessage(
            "the dividends of investment account [life insurance] could not be read: no table");
  }

  @Test
  void aStopWhileReadingDividendsIsNotAProblemOfThePolicy() {
    TimeoutException closed = new TimeoutException("closed");

    assertThatThrownBy(() ->
            read(
                policyWithDividends(),
                new Wanted(true, true),
                policy -> bondAndGrowth(),
                () -> {
                  stopped.set(true);
                  throw closed;
                }))
        .isSameAs(closed);
    assertThat(pages).isEmpty();
  }

  /** Fee, unknown type and unreadable row. */
  private PolicyTransactions transactionsOf(Account policy, int count) {
    return FundTransactionTable.read(
        policy, transactionsOfTheOpenPolicy().subList(0, count), LocalDate.now());
  }

  private List<FundTransactionRow> transactionsOfTheOpenPolicy() {
    String date = LocalDate.now().format(DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH));
    return List.of(
        new FundTransactionRow(
            0, "1-Policy Fee--Example Growth", date, "1.250 SGD40.00", "50.00 SGD"),
        new FundTransactionRow(
            0, "1-Fund Switch--Example Growth", date, "1.250 SGD40.00", "50.00 SGD"),
        new FundTransactionRow(0, "1-Policy Fee--Example Growth", date, "unknown", "50.00 SGD"));
  }

  @Test
  void fundTransactionsAreReadForPoliciesWithABanktivityAccount(CapturedOutput output)
      throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, true),
            policy -> bondAndGrowth(),
            List::of,
            policy -> transactionsOf(policy, 3));

    assertThat(result.prices()).hasSize(2);
    assertThat(result.trades()).singleElement().extracting(PolicyTrade::symbol).isEqualTo("exgr");
    assertThat(result.toCheck()).containsOnlyKeys("life insurance");
    assertThat(result.toCheck().get("life insurance"))
        .singleElement()
        .asString()
        .contains("Fund Switch");
    assertThat(result.problems()).singleElement().asString().contains("[unknown]");
    assertThat(output).contains("Policy Fee of 50.00").doesNotContain("P-11", "P-22");
  }

  @Test
  void fundTransactionsAreNotReadWhenOnlyPricesAreWanted() throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            PRICES,
            policy -> bondAndGrowth(),
            List::of,
            policy -> {
              throw new AssertionError("fund transactions were read");
            });

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void fundTransactionsThatCannotBeReadKeepTheRest() throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, true),
            policy -> bondAndGrowth(),
            () -> dividendsOfTheOpenPolicy().subList(0, 1),
            policy -> {
              throw new IllegalStateException("no table for P-22");
            });

    assertThat(result.prices()).hasSize(2);
    assertThat(result.dividends()).containsExactly(DIVIDEND);
    assertThat(result.problems())
        .containsExactly(
            "the fund transactions of investment account [life insurance] could not be read: no"
                + " table for ***");
  }

  @Test
  void dividendsThatCannotBeReadKeepTheFundTransactions() throws Exception {
    SiteResult result =
        read(
            policyWithDividends(),
            new Wanted(true, true),
            policy -> bondAndGrowth(),
            () -> {
              throw new IllegalStateException("no table");
            },
            policy -> transactionsOf(policy, 1));

    assertThat(result.trades()).hasSize(1);
    assertThat(result.problems()).hasSize(1);
  }

  @Test
  void policiesOfOneAccountKeepTheirEqualTransactions() throws Exception {
    Site site = twoPolicies();
    site.getAccounts()
        .forEach(account -> {
          account.setBanktivityAccount("life insurance");
          account.setFunds(Map.of("Example Growth", "exgr"));
        });

    SiteResult result =
        read(
            site,
            new Wanted(true, false),
            policy -> bondAndGrowth(),
            List::of,
            policy -> transactionsOf(policy, 2));

    assertThat(result.trades()).hasSize(2);
    assertThat(result.toCheck().get("life insurance")).hasSize(2);
  }
}
