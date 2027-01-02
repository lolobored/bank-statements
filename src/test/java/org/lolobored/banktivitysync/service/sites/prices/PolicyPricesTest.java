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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class PolicyPricesTest {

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
    return PolicyPrices.read(
        site,
        policy -> {
          opened.add(policy);
          return policies.read(policy);
        },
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

    assertThatThrownBy(() -> PolicyPrices.read(twoPolicies(), failing, driver, browsers, arguments))
        .hasMessageContaining("could not be read: down");
    assertThat(folder.toFile().list()).anyMatch(name -> name.startsWith("error-great eastern-"));

    when(browsers.isClosing()).thenReturn(true);
    assertThatThrownBy(() -> PolicyPrices.read(twoPolicies(), failing, driver, browsers, arguments))
        .hasMessage("down");

    when(browsers.isClosing()).thenReturn(false);
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(
              () -> PolicyPrices.read(twoPolicies(), failing, driver, browsers, arguments))
          .hasMessage("down");
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }
}
