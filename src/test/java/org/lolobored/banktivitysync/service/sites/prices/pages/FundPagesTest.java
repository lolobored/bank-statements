package org.lolobored.banktivitysync.service.sites.prices.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.lolobored.banktivitysync.service.dividends.DividendRow;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionRow;
import org.lolobored.banktivitysync.service.investment.policy.RoyalLondonTransactionRow;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriver.Navigation;
import org.openqa.selenium.WebElement;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** What the fund pages make of what their scripts return; the scripts need a real page. */
@ExtendWith(OutputCaptureExtension.class)
class FundPagesTest {

  private final WebDriver driver =
      mock(
          WebDriver.class,
          withSettings()
              .extraInterfaces(JavascriptExecutor.class)
              .defaultAnswer(RETURNS_DEEP_STUBS));
  private final JavascriptExecutor js = (JavascriptExecutor) driver;

  @BeforeEach
  void everythingIsOnThePage() {
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(element.isEnabled()).thenReturn(true);
    when(driver.findElement(any(By.class))).thenReturn(element);
    when(driver.getCurrentUrl()).thenReturn("https://example.test/dashboard/policy-details-in");
  }

  private static Map<String, String> row(String name, String price) {
    return price == null ? Map.of("name", name) : Map.of("name", name, "price", price);
  }

  @Test
  void greatEasternPricesAreTakenAsShownAndMayBeMissing() {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn("clicked", List.of(row("Fund A", "1.234"), row("Fund B", null)));

    List<FundRow> rows =
        new GreatEasternFundPage(driver, 1, "https://example.test/dashboard").readFunds("111");

    assertThat(rows)
        .containsExactly(
            new FundRow("Fund A", new BigDecimal("1.234")), new FundRow("Fund B", null));
  }

  @Test
  void royalLondonPricesAreInPounds() throws Exception {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", "123.45678"), row("Fund B", null))));

    List<FundRow> rows = royalLondon().readFunds("222");

    assertThat(rows)
        .containsExactly(
            new FundRow("Fund A", new BigDecimal("1.234568")), new FundRow("Fund B", null));
  }

  @Test
  void royalLondonWaitsForARealPrice() {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", null))));

    assertThatThrownBy(() -> royalLondon().readFunds("222")).isInstanceOf(TimeoutException.class);
  }

  private static final String LIST = "https://example.test/EService/frames";

  private RoyalLondonFundPage royalLondon() {
    return new RoyalLondonFundPage(driver, 1, LIST);
  }

  private static By link(String policy) {
    return By.xpath("//a[normalize-space(text())='" + policy + "']");
  }

  /** The policies whose link the frame shows; a policy's own page shows none. */
  private void listing(String... policies) {
    WebElement element = driver.findElement(By.id("any"));
    when(driver.findElements(any(By.class))).thenReturn(List.of());
    for (String policy : policies) {
      when(driver.findElements(link(policy))).thenReturn(List.of(element));
    }
  }

  @Test
  void royalLondonGoesBackToThePolicyListOnceItLeftIt() throws Exception {
    Navigation navigation = mock(Navigation.class);
    when(driver.navigate()).thenReturn(navigation);
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", null))))
        .thenReturn(Map.of("funds", List.of(row("Fund A", "100"))));
    RoyalLondonFundPage page = royalLondon();
    listing();

    // right after the login, the list may still be loading
    page.readFunds("111");
    verifyNoInteractions(navigation);

    page.readFunds("222");
    verify(navigation).to(LIST);
  }

  @Test
  void royalLondonGoesBackAfterAPolicyThatFailed() {
    Navigation navigation = mock(Navigation.class);
    when(driver.navigate()).thenReturn(navigation);
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", null))));
    RoyalLondonFundPage page = royalLondon();
    listing();
    assertThatThrownBy(() -> page.readFunds("111")).isInstanceOf(TimeoutException.class);
    verifyNoInteractions(navigation);

    assertThatThrownBy(() -> page.readFunds("222")).isInstanceOf(TimeoutException.class);
    verify(navigation).to(LIST);
  }

  @Test
  void royalLondonStaysWhereTheNextPolicyIsListed() throws Exception {
    Navigation navigation = mock(Navigation.class);
    when(driver.navigate()).thenReturn(navigation);
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", "100"))));
    RoyalLondonFundPage page = royalLondon();
    listing("222");

    page.readFunds("111");
    page.readFunds("222");

    verifyNoInteractions(navigation);
  }

  @Test
  void greatEasternGoesBackToTheDashboardAfterAPolicyThatFailed() {
    Navigation navigation = mock(Navigation.class);
    when(driver.navigate()).thenReturn(navigation);
    when(driver.getCurrentUrl()).thenReturn("https://example.test/policy-details-in");
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn("clicked", List.of(), "clicked", List.of(row("Fund A", "1")));
    GreatEasternFundPage page =
        new GreatEasternFundPage(driver, 1, "https://example.test/dashboard");
    assertThatThrownBy(() -> page.readFunds("111")).hasMessageContaining("No fund rows");

    assertThat(page.readFunds("222")).hasSize(1);

    verify(navigation, times(2)).to("https://example.test/dashboard");
  }

  private List<DividendRow> greatEasternDividendsOf(Object... scriptResults) {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(scriptResults[0], Arrays.copyOfRange(scriptResults, 1, scriptResults.length));
    return new GreatEasternFundPage(driver, 1, "https://example.test/dashboard").readDividends();
  }

  @Test
  void greatEasternDividends() {
    Map<String, String> row =
        Map.of("fund", "Fund A", "method", "1%DIRECT CREDIT", "payment", "5.00 SGD21 Dec 2026");

    // no table yet, then no row yet
    assertThat(greatEasternDividendsOf(null, List.of(), List.of(row)))
        .containsExactly(new DividendRow("Fund A", "1%DIRECT CREDIT", "5.00 SGD21 Dec 2026"));
  }

  @Test
  void greatEasternTableWithoutDividends(CapturedOutput output) {
    assertThat(greatEasternDividendsOf(List.of())).isEmpty();

    assertThat(output).contains("WARN", "no dividend after 1 seconds");
  }

  @Test
  void greatEasternLogsNoPolicyNumber(CapturedOutput output) {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn("clicked", List.of(row("Fund A", "1")));

    new GreatEasternFundPage(driver, 1, "https://example.test/dashboard").readFunds("0123456789");

    assertThat(output).contains("Found 1 fund rows").doesNotContain("0123456789");
  }

  @Test
  void greatEasternPageWithoutTheDividendTable() {
    assertThatThrownBy(() -> greatEasternDividendsOf(new Object[] {null}))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Dividend/Coupon Information");
  }

  private List<FundTransactionRow> greatEasternTransactionsOf(Object... scriptResults) {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(scriptResults[0], Arrays.copyOfRange(scriptResults, 1, scriptResults.length));
    return new GreatEasternFundPage(driver, 1, "https://example.test/dashboard")
        .readFundTransactions(LocalDate.of(2026, 11, 3));
  }

  @Test
  void greatEasternFundTransactions() {
    Map<String, String> row =
        Map.of(
            "table", "2",
            "typeAndFund", "1-Policy Fee--Fund A",
            "date", "14 Dec 2026",
            "priceAndUnits", "1.250 SGD40.00",
            "amount", "50.00 SGD");

    assertThat(greatEasternTransactionsOf(null, List.of(), List.of(row), false))
        .containsExactly(
            new FundTransactionRow(
                2, "1-Policy Fee--Fund A", "14 Dec 2026", "1.250 SGD40.00", "50.00 SGD"));
  }

  @Test
  void greatEasternTableWithoutFundTransactions(CapturedOutput output) {
    assertThat(greatEasternTransactionsOf(List.of())).isEmpty();

    assertThat(output).contains("WARN", "no fund transaction after 1 seconds");
  }

  @Test
  void greatEasternPageWithoutTheFundTransactions() {
    assertThatThrownBy(() -> greatEasternTransactionsOf(new Object[] {null}))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("Fund Transaction Records");
  }

  private static final List<String> TITLES =
      List.of("Date", "Fund", "Type", "Amount (£)", "Price (p)", "Units");

  private static final List<String> DIVIDEND =
      List.of("31/12/2026", "Fund A", "", "Regular AMC", "30.00", "120.00", "25.000");

  private static final List<String> NO_TRANSACTION =
      List.of("No transaction information found for the selected criteria");

  @SafeVarargs
  private static Map<String, Object> tab(List<String> titles, List<String>... rows) {
    return Map.of("titles", titles, "rows", List.of(rows));
  }

  /** The tab as it is first shown, whether its dates could be set, and the tab after that. */
  private List<RoyalLondonTransactionRow> royalLondonTransactionsOf(Object... scriptResults) {
    when(js.executeScript(anyString(), any(Object[].class)))
        // the click on the tab
        .thenReturn(null, scriptResults);
    return royalLondon().readTransactions(LocalDate.of(2026, 11, 3));
  }

  @Test
  void royalLondonTransactions() {
    // no title yet, then no row yet; none for the site's own dates; then no row yet
    assertThat(
            royalLondonTransactionsOf(
                tab(List.of()),
                tab(TITLES),
                tab(TITLES, NO_TRANSACTION),
                true,
                tab(TITLES),
                tab(TITLES, DIVIDEND, List.of("For more information, click"))))
        .containsExactly(
            new RoyalLondonTransactionRow(
                "31/12/2026", "Fund A", "Regular AMC", "30.00", "120.00", "25.000"));
  }

  @Test
  void royalLondonTransactionsStartAtTheGivenDate() {
    royalLondonTransactionsOf(tab(TITLES, DIVIDEND), true, tab(TITLES, DIVIDEND));

    verify(js).executeScript(contains("txtFrmDate"), eq("03/11/2026"));
  }

  @Test
  void royalLondonWithoutTransactions() {
    assertThat(
            royalLondonTransactionsOf(
                tab(TITLES, DIVIDEND), true, tab(TITLES, NO_TRANSACTION, List.of("For more"))))
        .isEmpty();
  }

  @Test
  void royalLondonTransactionsWithoutADateField() {
    // those shown may not go back far enough
    assertThatThrownBy(() -> royalLondonTransactionsOf(tab(TITLES, DIVIDEND), false))
        .hasMessageContaining("Transactions tab");
  }

  @Test
  void royalLondonLogsNoPolicyNumber(CapturedOutput output) throws Exception {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", "100"))));
    listing("0123456789");

    royalLondon().readFunds("0123456789");

    assertThat(output).contains("Found 1 fund rows").doesNotContain("0123456789");
  }

  @Test
  void royalLondonTransactionsThatNeverLoad() {
    assertThatThrownBy(() -> royalLondonTransactionsOf(tab(TITLES)))
        .hasMessageContaining("Transactions tab");
    assertThatThrownBy(() -> royalLondonTransactionsOf(tab(TITLES, DIVIDEND), true, tab(TITLES)))
        .hasMessageContaining("Transactions tab");
  }

  @Test
  void royalLondonTransactionsWithOtherTitles() {
    List<String> swapped = List.of("Date", "Fund", "Type", "Price (p)", "Amount (£)", "Units");

    assertThatThrownBy(() -> royalLondonTransactionsOf(tab(swapped, DIVIDEND)))
        .hasMessageContaining("Transactions tab");
  }

  @Test
  void royalLondonTransactionsWithOtherCells() {
    Map<String, Object> shown = tab(TITLES, DIVIDEND, DIVIDEND.subList(0, 6));

    assertThatThrownBy(() -> royalLondonTransactionsOf(shown, true, shown))
        .hasMessageContaining("Transactions tab");
  }

  @Test
  void royalLondonWithoutATransactionsTab() {
    when(driver.findElement(By.id("MemDetsTabHeader4")))
        .thenThrow(new NoSuchElementException("no such element"));

    assertThatThrownBy(() -> royalLondon().readTransactions(LocalDate.of(2026, 11, 3)))
        .hasMessageContaining("Transactions tab");
  }

  private static Map<String, String> fee(String date) {
    return Map.of(
        "table", "2",
        "typeAndFund", "1-Policy Fee--Fund A",
        "date", date,
        "priceAndUnits", "1.250 SGD40.00",
        "amount", "50.00 SGD");
  }

  @Test
  void greatEasternLoadsMoreTransactionsUntilTheGivenDate() {
    List<Map<String, String>> first = List.of(fee("29 Dec 2026"), fee("28 Nov 2026"));
    List<Map<String, String>> second =
        List.of(fee("29 Dec 2026"), fee("28 Nov 2026"), fee("29 Oct 2026"), fee("20 Oct 2026"));

    // the old rows are still shown just after the click
    assertThat(greatEasternTransactionsOf(first, true, first, second)).hasSize(4);

    verify(js, times(1)).executeScript(contains("loadMore"), any(Object[].class));
  }

  /** Two rows were seen in the wrong order, a day apart. */
  @Test
  void greatEasternLoadsMoreWhenTheLastRowIsBarelyOlder() {
    List<Map<String, String>> first = List.of(fee("2 Nov 2026"));
    List<Map<String, String>> second = List.of(fee("2 Nov 2026"), fee("3 Nov 2026"));

    assertThat(greatEasternTransactionsOf(first, true, second, false)).hasSize(2);
  }

  @Test
  void greatEasternLoadsNoMoreWhenTheLastRowIsOldEnough() {
    assertThat(greatEasternTransactionsOf(List.of(fee("1 Oct 2026")))).hasSize(1);

    verify(js, never()).executeScript(contains("loadMore"), any(Object[].class));
  }

  @Test
  void greatEasternTransactionsEndBeforeTheGivenDate() {
    assertThat(greatEasternTransactionsOf(List.of(fee("29 Dec 2026")), false)).hasSize(1);
  }

  @Test
  void greatEasternTransactionsThatDoNotLoadAreNotTakenForTheEnd() {
    List<Map<String, String>> first = List.of(fee("29 Dec 2026"));

    assertThatThrownBy(() -> greatEasternTransactionsOf(first, true, first))
        .hasMessageContaining("Load More");
  }

  @Test
  void greatEasternStopsLoadingAtSomePoint() {
    List<Map<String, String>> rows = new ArrayList<>();
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenAnswer(i -> {
          if (i.<String>getArgument(0).contains("loadMore")) return true;
          rows.add(fee("no date"));
          return List.copyOf(rows);
        });

    assertThatThrownBy(() ->
            new GreatEasternFundPage(driver, 1, "https://example.test/dashboard")
                .readFundTransactions(LocalDate.of(2026, 11, 3)))
        .hasMessageContaining("Load More");
  }
}
