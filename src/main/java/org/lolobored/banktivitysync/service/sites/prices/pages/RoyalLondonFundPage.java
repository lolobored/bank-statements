package org.lolobored.banktivitysync.service.sites.prices.pages;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.service.investment.policy.RoyalLondonTransactionRow;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RoyalLondonFundPage {

  private static final Logger logger = LoggerFactory.getLogger(RoyalLondonFundPage.class);

  // Stable ID on the Investments tab <td> — inner text is "Investments" but CSS renders uppercase
  private static final By INVESTMENTS_TAB = By.id("MemDetsTabHeader5");

  private static final BigDecimal PENCE_TO_GBP = BigDecimal.valueOf(100);

  // Extract fund rows from the Investments table.
  // Row layout verified against the live portal (May 2026):
  //   [0] Fund manager | [1] Fund name | [2] info-icon | [3] Units | [4] Price(p) | [5] Value(£) |
  // [6] Protected rights(£)
  // Also extracts the "Value as at DD/MM/YYYY" date cell to derive the price date.
  // Headers and totals apart, every named row is a fund, without a price when the cell has none:
  // a fund left out would be reported as missing from the page. A totals row is named "Total" or
  // "Totals", or starts so, followed by ":" or "value": funds can have "Total" in their name.
  private static final String EXTRACT_INVESTMENTS_JS =
      "var result = { funds: [], currency: 'GBP' };"
          + "var rows = document.querySelectorAll('table tr');"
          + "for (var i = 0; i < rows.length; i++) {"
          + "  var cells = rows[i].querySelectorAll('td');"
          + "  if (cells.length >= 6) {"
          + "    var name = cells[1].textContent.trim();"
          + "    var price = cells[4].textContent.trim().replace(/,/g, '');"
          + "    if (name && /^[\\d.]+$/.test(price)) {"
          + "      result.funds.push({ name: name, price: price });"
          + "    } else if (name && !/^(fund name$|totals?(\\s*:|\\s+value\\b|$))/i.test(name)) {"
          + "      result.funds.push({ name: name, price: null });"
          + "    }"
          + "  }"
          + "}"
          + "return result;";

  private static final By TRANSACTIONS_TAB = By.id("MemDetsTabHeader4");

  private static final List<String> TRANSACTION_TITLES =
      List.of("Date", "Fund", "Type", "Amount (£)", "Price (p)", "Units");

  private static final DateTimeFormatter TYPED_DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu");

  private static final String NO_TRANSACTION = "No transaction information found";

  // The titles are in a table of their own. While the rows load there is none.
  private static final String EXTRACT_TRANSACTIONS_JS =
      "var text = function(e) { return e.textContent.replace(/\\s+/g, ' ').trim(); };"
          + "var all = function(s, e) { return Array.from(e.querySelectorAll(s)); };"
          + "return {"
          + "  titles: all('#MemDetsTabPage4 th', document).map(text)"
          + "    .filter(function(t) { return t; }),"
          + "  rows: all('#DIVTRN tr', document).map(function(r) { return all('td', r).map(text); })"
          + "};";

  // Empties the table first, so that the rows read next are those of the new date.
  private static final String REFRESH_TRANSACTIONS_JS =
      "var from = document.querySelector('#MemDetsTabPage4 input[name=txtFrmDate]');"
          + "var refresh = document.querySelector('#MemDetsTabPage4 #refbtn2');"
          + "if (!from || !refresh) return false;"
          + "from.value = arguments[0];"
          + "document.querySelectorAll('#DIVTRN tr').forEach(function(r) { r.remove(); });"
          + "refresh.click();"
          + "return true;";

  private final WebDriver driver;
  private final WebDriverWait wait;
  private final String policyListUrl;
  private boolean first = true;

  /**
   * @param policyListUrl the address after the login, whose frame lists the policies
   */
  public RoyalLondonFundPage(WebDriver driver, int waitSeconds, String policyListUrl) {
    this.driver = driver;
    this.policyListUrl = policyListUrl;
    this.wait = new WebDriverWait(driver, Duration.ofSeconds(waitSeconds));
  }

  /** The funds of a policy, priced in pounds. */
  public List<FundRow> readFunds(String policyNumber) throws InterruptedException {
    navigateToInvestmentsTab(policyNumber);
    return extractFunds();
  }

  private void navigateToInvestmentsTab(String policyNumber) throws InterruptedException {
    logger.info("Navigating to Investments tab...");

    driver.switchTo().defaultContent();
    driver.switchTo().frame("frameBody");

    By policyLink = By.xpath("//a[normalize-space(text())='" + policyNumber + "']");
    // for the first policy the list may still be loading; another one may have replaced it
    if (!first && driver.findElements(policyLink).isEmpty()) {
      logger.info("Returning to the policy list...");
      driver.navigate().to(policyListUrl);
      driver.switchTo().defaultContent();
      driver.switchTo().frame("frameBody");
    }
    first = false;
    wait.until(ExpectedConditions.elementToBeClickable(policyLink)).click();

    // Re-acquire frame reference after frameBody navigates to meminf.asp
    driver.switchTo().defaultContent();
    driver.switchTo().frame("frameBody");

    WebElement investmentsTab =
        wait.until(ExpectedConditions.presenceOfElementLocated(INVESTMENTS_TAB));
    ((JavascriptExecutor) driver).executeScript("arguments[0].click();", investmentsTab);
    logger.info("Investments tab clicked, polling for fund data...");

    // Poll directly for the fund rows via the same JS that will extract them — most reliable
    // since the "Please wait" cell persists in the DOM even after data loads.
    wait.until(d -> {
      @SuppressWarnings("unchecked")
      Map<String, Object> result =
          (Map<String, Object>) ((JavascriptExecutor) d).executeScript(EXTRACT_INVESTMENTS_JS);
      if (result == null) return false;
      List<?> funds = (List<?>) result.get("funds");
      // a price, not only a row: rows without one show while the data loads
      return funds != null
          && funds.stream().anyMatch(fund -> ((Map<?, ?>) fund).get("price") != null);
    });
    logger.info("Investments data ready");
  }

  @SuppressWarnings("unchecked")
  private List<FundRow> extractFunds() {
    Map<String, Object> extracted =
        (Map<String, Object>) ((JavascriptExecutor) driver).executeScript(EXTRACT_INVESTMENTS_JS);

    driver.switchTo().defaultContent();

    if (extracted == null) {
      throw new RuntimeException(
          "No data extracted from Investments tab — page structure may have changed.");
    }

    List<Map<String, Object>> rows = (List<Map<String, Object>>) extracted.get("funds");
    if (rows == null || rows.isEmpty()) {
      throw new RuntimeException("No fund rows found on Investments tab.");
    }

    logger.info("Found {} fund rows on Investments tab", rows.size());

    return rows.stream()
        .map(row -> new FundRow((String) row.get("name"), pounds((String) row.get("price"))))
        .toList();
  }

  /**
   * The transactions since this date of the policy that {@link #readFunds} left open.
   *
   * @throws RuntimeException when the tab is missing or can't be understood
   */
  public List<RoyalLondonTransactionRow> readTransactions(LocalDate from) {
    driver.switchTo().defaultContent();
    driver.switchTo().frame("frameBody");
    JavascriptExecutor js = (JavascriptExecutor) driver;
    List<List<String>> rows;
    try {
      WebElement tab = wait.until(ExpectedConditions.presenceOfElementLocated(TRANSACTIONS_TAB));
      js.executeScript("arguments[0].click();", tab);
      // the first rows too: coming late, they would be taken for those of the date
      rows = wait.until(d -> shownTransactions());
      // those shown may not go back far enough
      if (!Boolean.TRUE.equals(
          js.executeScript(REFRESH_TRANSACTIONS_JS, TYPED_DATE.format(from)))) {
        throw new RuntimeException(
            "The start date of the Transactions tab can't be set: page structure may have"
                + " changed.");
      }
      rows = wait.until(d -> shownTransactions());
    } catch (TimeoutException e) {
      throw new RuntimeException(
          "The Transactions tab is missing, didn't load or can't be understood: page structure may"
              + " have changed.",
          e);
    }
    driver.switchTo().defaultContent();

    // the others have a single cell, with a message
    List<List<String>> transactions = rows.stream().filter(row -> row.size() != 1).toList();
    if (transactions.stream().anyMatch(row -> row.size() != 7)) {
      throw new RuntimeException(
          "The Transactions tab has a row that can't be understood: page structure may have"
              + " changed.");
    }
    logger.info("Found {} rows on the Transactions tab", transactions.size());
    return transactions.stream()
        // the third one is an icon
        .map(row ->
            new RoyalLondonTransactionRow(
                row.get(0), row.get(1), row.get(3), row.get(4), row.get(5), row.get(6)))
        .toList();
  }

  /** Null until there are rows, or the message that there are none, under the known titles. */
  @SuppressWarnings("unchecked")
  private List<List<String>> shownTransactions() {
    Map<String, Object> shown =
        (Map<String, Object>) ((JavascriptExecutor) driver).executeScript(EXTRACT_TRANSACTIONS_JS);
    if (shown == null || !TRANSACTION_TITLES.equals(shown.get("titles"))) return null;
    List<List<String>> rows = (List<List<String>>) shown.get("rows");
    boolean loaded =
        rows.stream()
            .anyMatch(row ->
                row.size() > 1 || (row.size() == 1 && row.get(0).startsWith(NO_TRANSACTION)));
    return loaded ? rows : null;
  }

  /** Prices on this portal are in pence. */
  private static BigDecimal pounds(String text) {
    BigDecimal pence = FundMatcher.price(text);
    return pence == null ? null : pence.divide(PENCE_TO_GBP, 6, RoundingMode.HALF_UP);
  }
}
