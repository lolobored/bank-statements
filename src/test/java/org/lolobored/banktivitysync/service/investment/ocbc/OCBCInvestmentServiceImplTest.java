package org.lolobored.banktivitysync.service.investment.ocbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry;
import org.lolobored.banktivitysync.service.investment.InvestmentReading;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.Wanted;

/** Texts laid out as OCBC shows them. Every reference, fund and figure is invented. */
class OCBCInvestmentServiceImplTest {

  private static final List<List<String>> HOLDINGS =
      List.of(
          List.of("Current Account SGD 11-1111-111111111", "Last FX", "1.0000"),
          List.of("Current Account SGD 11-1111-111111111", "Market value (SGD)", "1,012.30"),
          List.of("EXAMPLE Inc SGD-H-DIS", "Quantity", "1,200.505"),
          List.of("EXAMPLE Inc SGD-H-DIS", "Market value (SGD)", "9,999.00"),
          List.of("EXAMPLE Inc SGD-H-DIS", "Last price (SGD)", "10.1234"));

  private static final LocalDate TODAY = LocalDate.of(2026, 10, 20);
  private static final FundPrice PRICE =
      new FundPrice("EXMPL", "Example Inc SGD-H-DIS", new BigDecimal("10.1234"), TODAY);

  /** The Wealth Portfolio, which notes how far back its transactions were asked for. */
  private static final class Page implements WealthSource {
    Exception failure;
    LocalDate since;

    @Override
    public List<List<String>> readHoldings() {
      return HOLDINGS;
    }

    @Override
    public List<List<String>> readTransactions(LocalDate since) throws Exception {
      this.since = since;
      if (failure != null) throw failure;
      return List.of(row("2-Oct-26", "Dividends", "1-EXAMPLE Inc SGD-H-DIS", "REF1", "1.00 SGD"));
    }
  }

  private final Page page = new Page();

  @Test
  void pricesComeFromTheHoldings() throws Exception {
    InvestmentReading reading = read(importing(), new Wanted(true, true));

    assertThat(reading.prices()).containsExactly(PRICE);
    assertThat(reading.problems()).isEmpty();
    assertThat(reading.download().entries()).hasSize(1);
    assertThat(page.since).isEqualTo(LocalDate.of(2026, 9, 1));
  }

  @Test
  void aRecentStartStillAsksForAMonthOfTransactions() throws Exception {
    Account account = importing();
    account.setImportFrom("2026-10-19");

    read(account, new Wanted(true, true));

    assertThat(page.since).isEqualTo(TODAY.minusDays(35));
  }

  @Test
  void aFailureInTheTransactionsKeepsThePrices() throws Exception {
    page.failure = new IOException("x");

    InvestmentReading reading = read(importing(), new Wanted(true, true));

    assertThat(reading.prices()).containsExactly(PRICE);
    assertThat(reading.download()).isNull();
    assertThat(reading.problems()).singleElement().asString().contains("x", "ocbc funds");
  }

  @Test
  void anInterruptionWhileReadingTheTransactionsIsNotAProblem() {
    page.failure = new InterruptedException();

    assertThatThrownBy(() -> read(importing(), new Wanted(true, true)))
        .isInstanceOf(InterruptedException.class);
  }

  @Test
  void aFailureOfAnInterruptedThreadIsNotAProblem() {
    page.failure = new IllegalStateException("sleep interrupted");
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> read(importing(), new Wanted(true, true))).isSameAs(page.failure);
    } finally {
      assertThat(Thread.interrupted()).isTrue();
    }
  }

  @Test
  void withoutABanktivityAccountTheTransactionsAreNotOpened() throws Exception {
    InvestmentReading reading = read(account(), new Wanted(true, true));

    assertThat(page.since).isNull();
    assertThat(reading.prices()).containsExactly(PRICE);
    assertThat(reading.download()).isNull();
    assertThat(reading.problems()).isEmpty();
  }

  @Test
  void transactionsAreNotOpenedWhenNotWanted() throws Exception {
    InvestmentReading reading = read(importing(), new Wanted(false, true));

    assertThat(page.since).isNull();
    assertThat(reading.prices()).containsExactly(PRICE);
    assertThat(reading.download()).isNull();
    assertThat(reading.problems()).isEmpty();
  }

  @Test
  void aFundNoLongerHeldIsAProblemForThatFundOnly() throws Exception {
    Account account = importing();
    account.setFunds(Map.of("Example Inc SGD-H-DIS", "EXMPL", "Example Sold Fund", "SOLD"));

    InvestmentReading reading = read(account, new Wanted(true, true));

    assertThat(reading.prices()).containsExactly(PRICE);
    assertThat(reading.problems()).singleElement().asString().contains("[Example Sold Fund]");
    assertThat(reading.download()).isNotNull();
  }

  @Test
  void pricesAreLeftOutWhenNotWanted() throws Exception {
    Account account = importing();
    account.setFunds(Map.of("Example Inc SGD-H-DIS", "EXMPL", "Example Sold Fund", "SOLD"));

    InvestmentReading reading = read(account, new Wanted(true, false));

    assertThat(reading.prices()).isEmpty();
    assertThat(reading.problems()).isEmpty();
    assertThat(reading.download()).isNotNull();
  }

  @Test
  void readsTheTablesTexts() throws Exception {
    var download =
        read(
            row("30-Sept-26", "Interest Paid or Received", "", "11-1111-111111111", "0.12 SGD"),
            row("2-Oct-26", "Dividends", "12.34-EXAMPLE Inc SGD-H-DIS", "REF1.2..3", "12.34 SGD"),
            List.of(
                "5-Oct-26",
                "SELL - EXAMPLE Inc SGD-H-DIS",
                "Fixed Income Funds",
                "Ref No REF2",
                "-1,000.50",
                "10.123456789 SGD",
                "-10,000.00 SGD"),
            row(
                "5-Oct-26",
                "Securities Sale",
                "-1000.5-EXAMPLE Inc SGD-H-DIS",
                "REF2",
                "10,000.00 SGD"),
            row("6-Oct-26", "- Loan Drawdown", "Loans", "REF3", "-300.00 SGD"),
            row("6-Oct-26", "Loan Drawdown", "", "REF3", "300.00 SGD"));

    assertThat(download.toReport()).isEmpty();
    assertThat(download.entries())
        .containsExactlyInAnyOrder(
            new InvestmentEntry.Categorised(
                "11-1111-111111111",
                "Interest Paid or Received",
                LocalDate.of(2026, 9, 30),
                new BigDecimal("0.12"),
                "Interest Paid"),
            new InvestmentEntry.Dividend(
                "REF1.2..3", LocalDate.of(2026, 10, 2), new BigDecimal("12.34"), "EXMPL"),
            new InvestmentEntry.Sell(
                "REF2",
                LocalDate.of(2026, 10, 5),
                new BigDecimal("10000.00"),
                "EXMPL",
                new BigDecimal("1000.50"),
                new BigDecimal("10.123456789"),
                new BigDecimal("128.52")),
            new InvestmentEntry.Transfer(
                "REF3",
                "Loan Drawdown",
                LocalDate.of(2026, 10, 6),
                new BigDecimal("300.00"),
                "ocbc loan"));
    assertThat(download.cash()).isEqualByComparingTo("1012.30");
    assertThat(download.unitsByFund())
        .isEqualTo(Map.of("EXAMPLE Inc SGD-H-DIS", new BigDecimal("1200.505")));
  }

  @Test
  void aConversionIsReportedWithItsFund() throws Exception {
    var download =
        read(
            List.of(
                "2-Nov-26",
                "Conversion - EXAMPLE Inc SGD-H-DIS",
                "Fixed Income Funds",
                "Ref No REF4",
                "-81.4",
                "0.00 SGD",
                "0.00 SGD"));

    assertThat(download.entries()).isEmpty();
    assertThat(download.toReport())
        .singleElement()
        .asString()
        .contains("Conversion, EXAMPLE Inc SGD-H-DIS, -81.4 units");
  }

  @Test
  void holdingsWithoutCashAreNotTakenForZero() {
    assertThatThrownBy(() ->
            OCBCInvestmentServiceImpl.toDownload(
                List.of(), List.of(), account(), LocalDate.EPOCH, "SGD"))
        .isInstanceOf(IOException.class);
  }

  @SafeVarargs
  private static org.lolobored.banktivitysync.service.investment.InvestmentDownload read(
      List<String>... rows) throws IOException {
    return OCBCInvestmentServiceImpl.toDownload(
        HOLDINGS, List.of(rows), account(), LocalDate.of(2026, 9, 1), "SGD");
  }

  private InvestmentReading read(Account account, Wanted wanted) throws Exception {
    return OCBCInvestmentServiceImpl.read(page, account, wanted, TODAY);
  }

  private static Account importing() {
    Account account = account();
    account.setBanktivityAccount("ocbc funds");
    account.setImportFrom("2026-09-01");
    return account;
  }

  private static List<String> row(
      String date, String title, String detail, String reference, String amount) {
    return List.of(date, title, detail, "Ref No " + reference, "", "", amount);
  }

  private static Account account() {
    Account account = new Account();
    account.setFunds(Map.of("Example Inc SGD-H-DIS", "EXMPL"));
    account.setLoanAccount("ocbc loan");
    return account;
  }
}
