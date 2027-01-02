package org.lolobored.banktivitysync.service.scrapers.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentReading;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;
import org.openqa.selenium.support.ui.WebDriverWait;

/** What one OCBC session gives when parts of it fail. */
class OCBCServiceImplTest {

  @TempDir Path folder;

  private static final Wanted EVERYTHING = new Wanted(true, true);
  private static final FundPrice PRICE =
      new FundPrice("EXMPL", "Example Fund", new BigDecimal("10.1234"), LocalDate.of(2026, 10, 20));
  private static final InvestmentDownload DOWNLOAD =
      new InvestmentDownload(List.of(), List.of(), BigDecimal.ONE, Map.of());

  /** Each part gives what it was set up with, or throws it. */
  private static final class Session implements OCBCServiceImpl.Parts {
    final Statement debit = new Statement();
    Exception cashFailure;
    Exception investmentFailure;
    boolean closing;
    boolean closesOnFailure;
    InvestmentReading reading = new InvestmentReading(List.of(PRICE), DOWNLOAD, List.of());
    final List<String> read = new ArrayList<>();

    @Override
    public List<Statement> cash() throws Exception {
      read.add("cash");
      if (cashFailure != null) {
        closing = closesOnFailure;
        throw cashFailure;
      }
      return List.of(debit);
    }

    @Override
    public InvestmentReading investment(Account account) throws Exception {
      read.add(account.getId());
      if (investmentFailure != null) {
        closing = closesOnFailure;
        throw investmentFailure;
      }
      return reading;
    }
  }

  private final Session session = new Session();

  @Test
  void everythingIsReadInOneSession() throws Exception {
    SiteResult result = collect(EVERYTHING);

    assertThat(session.read).containsExactly("cash", "portfolio");
    assertThat(result.statements())
        .extracting(Statement::getAccountNumber)
        .containsExactly(null, "portfolio");
    assertThat(result.prices()).containsExactly(PRICE);
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void cashFailingStillReadsTheInvestments() throws Exception {
    session.cashFailure = new IOException("no csv");

    SiteResult result = collect(EVERYTHING);

    assertThat(result.problems())
        .containsExactly("debit and credit accounts could not be read: no csv");
    assertThat(result.prices()).containsExactly(PRICE);
    assertThat(result.statements()).hasSize(1);
  }

  @Test
  void pricesOnlySkipsTheCashAccounts() throws Exception {
    session.reading = new InvestmentReading(List.of(PRICE), null, List.of());

    SiteResult result = collect(new Wanted(false, true));

    assertThat(session.read).containsExactly("portfolio");
    assertThat(result.statements()).isEmpty();
    assertThat(result.prices()).containsExactly(PRICE);
  }

  @Test
  void aFailedInvestmentKeepsTheCashStatements() throws Exception {
    session.investmentFailure = new IOException("no holdings");

    SiteResult result = collect(EVERYTHING);

    assertThat(result.statements()).containsExactly(session.debit);
    assertThat(result.problems())
        .containsExactly("investment account [ocbc funds] could not be read: no holdings");
  }

  @Test
  void whatTheReadingCouldNotReadIsPassedOn() throws Exception {
    session.reading = new InvestmentReading(List.of(PRICE), null, List.of("no transactions"));

    SiteResult result = collect(EVERYTHING);

    assertThat(result.problems()).containsExactly("no transactions");
    assertThat(result.statements()).containsExactly(session.debit);
  }

  @Test
  void nothingReadAtAllIsAFailure() {
    session.cashFailure = new IOException("no csv");
    session.investmentFailure = new IOException("no holdings");

    assertThatThrownBy(() -> collect(EVERYTHING))
        .hasMessageContaining("no csv")
        .hasMessageContaining("no holdings");
  }

  @Test
  void aSingleFailureWithNothingReadSaysWhatFailed() {
    session.cashFailure = new IOException("no csv");
    Site site = site();
    site.setAccounts(List.of(account("savings", Account.DEBIT, "ocbc savings")));

    assertThatThrownBy(() -> collect(site, new Wanted(true, false)))
        .hasMessage("debit and credit accounts could not be read: no csv");
  }

  @Test
  void noAccountNumberIsInAProblem() throws Exception {
    Site site = site();
    site.getAccounts().get(1).setId("Wealth Portfolio - 1234567890-1");
    session.investmentFailure =
        new IOException("Could not find account: wealthportfolio12345678901");

    SiteResult result = collect(site, EVERYTHING);

    assertThat(result.problems())
        .containsExactly(
            "investment account [ocbc funds] could not be read: Could not find account: ***");
  }

  @ParameterizedTest
  @ValueSource(strings = {Account.DEBIT, Account.CREDIT})
  void aMistypedCashAccountIsNamedAsInBanktivity(String type) throws Exception {
    // the dashboard shows no account at all; the name in Banktivity holds the id
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(element.isEnabled()).thenReturn(true);
    WebDriver driver =
        mock(
            WebDriver.class,
            withSettings().extraInterfaces(JavascriptExecutor.class, Interactive.class));
    when(driver.findElement(any())).thenReturn(element);
    Site site = site();
    site.setWaitTime(1);
    site.getAccounts().get(0).setId("360 Acount");
    site.getAccounts().get(0).setType(type);
    site.getAccounts().get(0).setBanktivityAccount("ocbc 360 acount");
    try {
      new OCBCServiceImpl()
          .cashStatements(
              driver,
              new WebDriverWait(driver, Duration.ofSeconds(1)),
              site,
              folder.toFile(),
              new AtomicBoolean());
    } catch (Exception e) {
      session.cashFailure = e;
    }

    SiteResult result = collect(site, EVERYTHING);

    assertThat(result.problems())
        .singleElement()
        .asString()
        .startsWith("debit and credit accounts could not be read, failing at [ocbc 360 acount]: ")
        .contains("Could not find account: the " + type.toLowerCase() + " account")
        .doesNotContain("***", "360acount");
  }

  @Test
  void anInterruptionOfACashAccountStaysOne() {
    WebDriver driver =
        mock(WebDriver.class, withSettings().extraInterfaces(JavascriptExecutor.class));
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(driver.findElement(any())).thenReturn(element);
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() ->
              new OCBCServiceImpl()
                  .cashStatements(
                      driver,
                      new WebDriverWait(driver, Duration.ofSeconds(1)),
                      site(),
                      folder.toFile(),
                      new AtomicBoolean()))
          .isInstanceOf(InterruptedException.class);
    } finally {
      Thread.interrupted();
    }
  }

  @Test
  void noAccountNumberIsInTheFailureOfTheSite() {
    session.cashFailure = new IOException("Could not find account: 111111111111");
    session.investmentFailure = new IOException("no holdings");

    assertThatThrownBy(() -> collect(EVERYTHING))
        .hasStackTraceContaining("***")
        .satisfies(e -> assertThat(stackTrace(e)).doesNotContain("111111111111"));
  }

  @Test
  void anInvestmentAccountOnlyForPricesIsNamedByItsFunds() {
    Site site = site();
    site.getAccounts().get(1).setBanktivityAccount(null);
    session.investmentFailure = new IOException();

    assertThatThrownBy(() -> collect(site, new Wanted(false, true)))
        .hasMessage("an investment account with [Example Fund] could not be read: IOException");
  }

  @Test
  void aFailureWhileTheBrowsersCloseIsNotAProblem() {
    session.closesOnFailure = true;
    session.cashFailure = new NoSuchSessionException("closed");
    assertThatThrownBy(() -> collect(EVERYTHING)).isSameAs(session.cashFailure);
    assertThat(session.read).containsExactly("cash");

    session.closing = false;
    session.cashFailure = null;
    session.investmentFailure = new NoSuchSessionException("closed");
    assertThatThrownBy(() -> collect(EVERYTHING)).isSameAs(session.investmentFailure);
  }

  @Test
  void transactionsFailingWithNoPricesIsAFailureWhenNothingElseWasRead() {
    session.reading = new InvestmentReading(List.of(), null, List.of("no transactions"));
    session.cashFailure = new IOException("no csv");

    assertThatThrownBy(() -> collect(new Wanted(true, false)))
        .hasMessageContaining("no csv")
        .hasMessageContaining("no transactions");
  }

  @Test
  void aFundNotOnThePageDoesNotFailTheSite() throws Exception {
    session.reading = new InvestmentReading(List.of(), null, List.of("fund is not on the page"));

    SiteResult result = collect(new Wanted(false, true));

    assertThat(result.problems()).containsExactly("fund is not on the page");
  }

  @Test
  void anAccountWithNothingWantedFromItIsNotOpened() throws Exception {
    Site site = site();
    site.setAccounts(List.of(account("portfolio", Account.INVESTMENT, null)));

    collect(site, new Wanted(true, false));

    assertThat(session.read).containsExactly("cash");
  }

  @Test
  void anInterruptionIsNotAProblem() {
    session.cashFailure = new InterruptedException();
    assertThatThrownBy(() -> collect(EVERYTHING)).isSameAs(session.cashFailure);
    assertThat(session.read).containsExactly("cash");

    session.cashFailure = null;
    session.investmentFailure = new InterruptedException();
    assertThatThrownBy(() -> collect(EVERYTHING)).isSameAs(session.investmentFailure);
  }

  @Test
  void aFailureOfAnInterruptedThreadIsNotAProblem() {
    session.cashFailure = new IllegalStateException("sleep interrupted");
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> collect(EVERYTHING)).isSameAs(session.cashFailure);
      assertThat(session.read).containsExactly("cash");
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }

  private SiteResult collect(Wanted wanted) throws Exception {
    return collect(site(), wanted);
  }

  private SiteResult collect(Site site, Wanted wanted) throws Exception {
    return OCBCServiceImpl.collect(
        site, wanted, session, () -> session.closing || Thread.currentThread().isInterrupted());
  }

  private static String stackTrace(Throwable e) {
    StringWriter text = new StringWriter();
    e.printStackTrace(new PrintWriter(text));
    return text.toString();
  }

  private static Site site() {
    Site site = new Site();
    Account portfolio = account("portfolio", Account.INVESTMENT, "ocbc funds");
    portfolio.setFunds(Map.of("Example Fund", "EXMPL"));
    site.setAccounts(List.of(account("savings", Account.DEBIT, "ocbc savings"), portfolio));
    return site;
  }

  private static Account account(String id, String type, String banktivityAccount) {
    Account account = new Account();
    account.setId(id);
    account.setType(type);
    account.setBanktivityAccount(banktivityAccount);
    return account;
  }
}
