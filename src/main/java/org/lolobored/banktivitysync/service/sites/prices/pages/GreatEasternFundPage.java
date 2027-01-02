package org.lolobored.banktivitysync.service.sites.prices.pages;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.service.dividends.DividendRow;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GreatEasternFundPage {

  private static final Logger logger = LoggerFactory.getLogger(GreatEasternFundPage.class);

  // Finds the smallest DOM element whose textContent contains BOTH the policy number AND
  // "View Policy Details" (i.e. the card container), then clicks the cv-footer--view-all
  // span inside it. Class-agnostic — doesn't assume a specific container class name.
  // AngularJS 1.x ng-click handlers accept untrusted JS clicks (confirmed May 2026).
  private static final String CLICK_VIEW_DETAILS_JS =
      "var policyNumber = arguments[0];"
          + "var all = document.querySelectorAll('*');"
          + "var minLen = Infinity; var cardEl = null;"
          + "for (var i = 0; i < all.length; i++) {"
          + "  var t = all[i].textContent;"
          + "  if (t.indexOf(policyNumber) >= 0 && t.indexOf('View Policy Details') >= 0 && t.length < minLen) {"
          + "    minLen = t.length; cardEl = all[i];"
          + "  }"
          + "}"
          + "if (!cardEl) return 'not-found';"
          + "var span = cardEl.querySelector('span.cv-footer--view-all');"
          + "if (span) { span.click(); return 'clicked'; }"
          + "return 'not-found';";

  // Extracts fund name, unit price, and currency from the Fund Details table.
  // Table layout verified against the live GE portal (May 2026):
  //   cells[0] = fund name
  //   cells[1] = asset class  (rows whose cells[1] contains "Total" are skipped)
  //   cells[2] = "DD MMM YYYYprice CURR" — date and price concatenated without separator
  //   cells[3] = value + units
  //   cells[4] = apportionment rate
  // Regex anchors on the date prefix to avoid capturing the year digits as part of the price.
  // Headers and totals apart, every named row is a fund, without a price when the cell has none:
  // a fund left out would be reported as missing from the page.
  private static final String EXTRACT_FUNDS_JS =
      "var result = [];"
          + "var rows = document.querySelectorAll('table tr');"
          + "for (var i = 0; i < rows.length; i++) {"
          + "  var cells = rows[i].querySelectorAll('td');"
          + "  if (cells.length < 3) continue;"
          + "  var name = cells[0].textContent.trim();"
          + "  var assetClass = cells[1].textContent.trim();"
          + "  if (!name || /^fund name$/i.test(name) || assetClass.indexOf('Total') >= 0) continue;"
          + "  var priceCellText = cells[2].textContent.trim();"
          + "  var m = priceCellText.match(/\\d{1,2}\\s+\\w+\\s+\\d{4}([\\d,.]+)\\s+([A-Z]{3})/);"
          + "  if (m) {"
          + "    result.push({ name: name, price: m[1].replace(/,/g, ''), currency: m[2] });"
          + "  } else {"
          + "    result.push({ name: name, price: null });"
          + "  }"
          + "}"
          + "return result;";

  // The rows of every table whose header row has the three titles, each in a cell of its own: a
  // table used for the page's layout has them all in one. Null without such a table.
  // Only a screenshot of this table was seen (January 2027), not its HTML, so:
  // - titles are compared without spaces and case, in th or td cells
  // - textContent is read, as the section may be collapsed
  // - columns are counted with colSpan
  // - a row with a single cell is a message such as "No records found"
  private static final String EXTRACT_DIVIDENDS_JS =
      "var titles = ['fundname', 'disbursementmethod', 'paymentamount'];"
          + "function texts(row) {"
          + "  var result = [];"
          + "  for (var i = 0; i < row.cells.length; i++) {"
          + "    result.push(row.cells[i].textContent.trim());"
          + "    for (var s = 1; s < row.cells[i].colSpan; s++) result.push('');"
          + "  }"
          + "  return result;"
          + "}"
          + "function plain(text) { return text.replace(/\\s+/g, '').toLowerCase(); }"
          + "var tables = document.querySelectorAll('table');"
          + "var result = null;"
          + "for (var t = 0; t < tables.length; t++) {"
          + "  var columns = null; var header = null;"
          + "  for (var r = 0; r < tables[t].rows.length; r++) {"
          + "    var row = tables[t].rows[r];"
          + "    var cells = texts(row);"
          + "    var names = cells.map(plain);"
          + "    if (!columns) {"
          + "      var found = titles.map(function(title) {"
          + "        return names.findIndex(function(name) { return name.indexOf(title) >= 0; });"
          + "      });"
          + "      if (found.indexOf(-1) < 0 && new Set(found).size === titles.length) {"
          + "        columns = found; header = names.join('|'); result = result || [];"
          + "      }"
          + "    } else if (row.cells.length > 1 && names.join('|') !== header) {"
          + "      result.push({ fund: cells[columns[0]] || '', method: cells[columns[1]] || '',"
          + "        payment: cells[columns[2]] || '' });"
          + "    }"
          + "  }"
          + "}"
          + "return result;";

  private static final int MAX_DIVIDENDS_WAIT_SECONDS = 10;

  private final WebDriver driver;
  private final WebDriverWait wait;
  private final Duration dividendsWait;
  private final String dashboardUrl;

  public GreatEasternFundPage(WebDriver driver, int waitSeconds, String dashboardUrl) {
    this.driver = driver;
    this.wait = new WebDriverWait(driver, Duration.ofSeconds(waitSeconds));
    this.dividendsWait = Duration.ofSeconds(Math.min(waitSeconds, MAX_DIVIDENDS_WAIT_SECONDS));
    this.dashboardUrl = dashboardUrl;
  }

  public List<FundRow> readFunds(String policyNumber) {
    navigateToPolicyDetails(policyNumber);
    return extractFunds(policyNumber);
  }

  /**
   * The dividends on the page that {@link #readFunds} left open.
   *
   * @throws RuntimeException when it has no table of them
   */
  public List<DividendRow> readDividends() {
    List<Map<String, String>> rows;
    try {
      // the rows too, as they may come after the titles
      rows =
          new WebDriverWait(driver, dividendsWait)
              .until(d -> {
                List<Map<String, String>> shown = extractDividends();
                return shown == null || shown.isEmpty() ? null : shown;
              });
    } catch (TimeoutException e) {
      rows = extractDividends();
    }
    if (rows == null) {
      throw new RuntimeException(
          "No \"Dividend/Coupon Information\" table with the expected columns: page structure may"
              + " have changed.");
    }
    logger.info("Found {} dividend rows", rows.size());
    return rows.stream()
        .map(row -> new DividendRow(row.get("fund"), row.get("method"), row.get("payment")))
        .toList();
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, String>> extractDividends() {
    return (List<Map<String, String>>)
        ((JavascriptExecutor) driver).executeScript(EXTRACT_DIVIDENDS_JS);
  }

  private void navigateToPolicyDetails(String policyNumber) {
    if (!driver.getCurrentUrl().contains("dashboard")) {
      logger.info("Returning to dashboard...");
      driver.navigate().to(dashboardUrl);
    }

    JavascriptExecutor js = (JavascriptExecutor) driver;
    // Wait for the policy number to appear, then wait for the View Policy Details spans —
    // the card header renders before the card body, so we need both in DOM before clicking.
    By policyText = By.xpath("//*[contains(normalize-space(.), '" + policyNumber + "')]");
    wait.until(ExpectedConditions.presenceOfElementLocated(policyText));
    wait.until(
        ExpectedConditions.presenceOfElementLocated(By.cssSelector("span.cv-footer--view-all")));

    logger.info("Clicking 'View Policy Details' for policy [{}]...", policyNumber);
    String result = (String) js.executeScript(CLICK_VIEW_DETAILS_JS, policyNumber);
    if ("not-found".equals(result)) {
      throw new RuntimeException(
          "Could not find 'View Policy Details' for policy ["
              + policyNumber
              + "]. Verify the policy number matches what is shown on the Great Eastern dashboard.");
    }

    wait.until(ExpectedConditions.urlContains("policy-details-in"));
    logger.info("Policy details page loaded for policy [{}]", policyNumber);
  }

  @SuppressWarnings("unchecked")
  private List<FundRow> extractFunds(String policyNumber) {
    // Fund data is loaded from API after Angular routing — wait for a table cell containing
    // an asset class value before extracting (page shows spinner + "No records found" until ready)
    wait.until(
        ExpectedConditions.presenceOfElementLocated(
            By.xpath(
                "//td[contains(normalize-space(.),'BONDS') or contains(normalize-space(.),'EQUITIES')"
                    + " or contains(normalize-space(.),'MIXED ASSETS') or contains(normalize-space(.),'MONEY MARKET')]")));

    List<Map<String, Object>> rows =
        (List<Map<String, Object>>) ((JavascriptExecutor) driver).executeScript(EXTRACT_FUNDS_JS);

    if (rows == null || rows.isEmpty()) {
      throw new RuntimeException(
          "No fund rows extracted from policy ["
              + policyNumber
              + "] — page structure may have changed.");
    }

    logger.info("Found {} fund rows on policy [{}] details page", rows.size(), policyNumber);

    return rows.stream()
        .map(row ->
            new FundRow((String) row.get("name"), FundMatcher.price((String) row.get("price"))))
        .toList();
  }
}
