package org.lolobored.banktivitysync.service.scrapers.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentReading;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;

/** What one OCBC session gives when parts of it fail. */
class OCBCServiceImplTest {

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
    InvestmentReading reading = new InvestmentReading(List.of(PRICE), DOWNLOAD, List.of());
    final List<String> read = new ArrayList<>();

    @Override
    public List<Statement> cash() throws Exception {
      read.add("cash");
      if (cashFailure != null) throw cashFailure;
      return List.of(debit);
    }

    @Override
    public InvestmentReading investment(Account account) throws Exception {
      read.add(account.getId());
      if (investmentFailure != null) throw investmentFailure;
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

    assertThat(result.problems()).containsExactly("no csv");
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
        .hasMessageContaining("no holdings")
        .hasCause(session.cashFailure);
  }

  @Test
  void aSingleFailureWithNothingReadIsThrownAsItIs() {
    session.cashFailure = new IOException("no csv");
    Site site = site();
    site.setAccounts(List.of(account("savings", Account.DEBIT, "ocbc savings")));

    assertThatThrownBy(() -> OCBCServiceImpl.collect(site, new Wanted(true, false), session))
        .isSameAs(session.cashFailure);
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

    OCBCServiceImpl.collect(site, new Wanted(true, false), session);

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
    return OCBCServiceImpl.collect(site(), wanted, session);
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
