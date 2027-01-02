package org.lolobored.banktivitysync.service.sites.prices.pages;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.service.dividends.DividendRow;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionRow;
import org.lolobored.banktivitysync.service.investment.policy.PolicyRows;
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

  // The rows of every table with a header row that has all the titles, each in a cell of its own: a
  // table used for the page's layout has them all in one. Arguments: the titles, the names their
  // texts are returned under, and a text that only the cells of a real row have. Each row also has
  // the number of its "table".
  // Only screenshots of these tables were seen (January 2027), not their HTML, so:
  // - titles are compared without spaces and case, in th or td cells
  // - textContent is read, as the section may be collapsed
  // - columns are counted with colSpan and rowSpan. The first title's cell may span rows. Another
  //   that does is left blank, which is reported: whose it is isn't sure
  // - a row with a single cell is a message such as "No records found"
  // Empty only when such a message is all there is. Null when nothing is understood: no such table,
  // or titles without any row, which may be in another table.
  private static final String EXTRACT_ROWS_JS =
      "var titles = arguments[0]; var keys = arguments[1]; var marker = arguments[2];"
          + "function plain(text) { return text.replace(/\\s+/g, '').toLowerCase(); }"
          + "var tables = document.querySelectorAll('table');"
          + "var result = []; var message = false; var titlesOnly = false;"
          + "for (var t = 0; t < tables.length; t++) {"
          + "  var columns = null; var header = null; var understood = false;"
          + "  var section = null; var spans = [];"
          + "  for (var r = 0; r < tables[t].rows.length; r++) {"
          + "    var row = tables[t].rows[r];"
          + "    if (row.parentNode !== section) { section = row.parentNode; spans = []; }"
          + "    var cells = []; var spanned = [];"
          + "    for (var c = 0, next = 0; next < row.cells.length || c < spans.length; c++) {"
          + "      if (spans[c] && spans[c].left > 0) {"
          + "        spans[c].left--; cells[c] = spans[c].text; spanned[c] = true;"
          + "      } else if (next < row.cells.length) {"
          + "        var cell = row.cells[next++];"
          + "        for (var s = 0; s < cell.colSpan; s++) {"
          + "          cells[c + s] = s === 0 ? cell.textContent.trim() : '';"
          + "          spans[c + s] = { left: (cell.rowSpan || Infinity) - 1, text: cells[c + s] };"
          + "        }"
          + "        c += cell.colSpan - 1;"
          + "      } else {"
          + "        cells[c] = '';"
          + "      }"
          + "    }"
          + "    var names = cells.map(plain);"
          + "    if (!columns) {"
          + "      var found = titles.map(function(title) {"
          + "        return names.findIndex(function(name) { return name.indexOf(title) >= 0; });"
          + "      });"
          + "      if (found.indexOf(-1) < 0 && new Set(found).size === titles.length) {"
          + "        columns = found; header = names.join('|');"
          + "      }"
          + "      continue;"
          + "    }"
          + "    var onlyTitles = Array.from(row.cells).every(function(x) { return x.tagName === 'TH'; });"
          + "    if (onlyTitles || names.join('|') === header || names.join('') === '') continue;"
          + "    understood = true;"
          + "    if (row.cells.length === 1 && spanned.length === 0) {"
          + "      if (names.join('').indexOf(marker) < 0) { message = true; continue; }"
          + "      cells = [cells.join('')]; columns.forEach(function(x, i) { if (i) spanned[x] = true; });"
          + "      cells[columns[0]] = cells[0];"
          + "    }"
          + "    var texts = { table: String(t) };"
          + "    columns.forEach(function(x, i) {"
          + "      texts[keys[i]] = i > 0 && spanned[x] ? '' : cells[x] || '';"
          + "    });"
          + "    result.push(texts);"
          + "  }"
          + "  if (columns && !understood) titlesOnly = true;"
          + "}"
          + "return result.length || (message && !titlesOnly) ? result : null;";

  /** A table of the page, whose rows are returned under these names. */
  private record Table(String name, List<String> titles, List<String> keys, String marker) {}

  private static final Table DIVIDENDS =
      new Table(
          "Dividend/Coupon Information",
          List.of("fundname", "disbursementmethod", "paymentamount"),
          List.of("fund", "method", "payment"),
          "directcredit");

  private static final Table FUND_TRANSACTIONS =
      new Table(
          "Fund Transaction Records",
          List.of("transactiontype", "priceeffectivedate", "transactionunits", "transactionamount"),
          List.of("typeAndFund", "date", "priceAndUnits", "amount"),
          "--");

  private static final int MAX_TABLE_WAIT_SECONDS = 10;

  /** Far more than 60 days of transactions need. */
  private static final int MAX_LOADS = 20;

  private static final int ORDER_MARGIN_DAYS = 7;

  // The button is removed once everything is shown. A hidden one works too, in a collapsed section.
  private static final String LOAD_MORE_TRANSACTIONS_JS =
      "var more = document.querySelector('#fundTransRecordDetail [ng-click*=\"loadMore\"]');"
          + "if (!more) return false;"
          + "more.click();"
          + "return true;";

  private final WebDriver driver;
  private final WebDriverWait wait;
  private final Duration tableWait;
  private final String dashboardUrl;

  public GreatEasternFundPage(WebDriver driver, int waitSeconds, String dashboardUrl) {
    this.driver = driver;
    this.wait = new WebDriverWait(driver, Duration.ofSeconds(waitSeconds));
    this.tableWait = Duration.ofSeconds(Math.min(waitSeconds, MAX_TABLE_WAIT_SECONDS));
    this.dashboardUrl = dashboardUrl;
  }

  public List<FundRow> readFunds(String policyNumber) {
    navigateToPolicyDetails(policyNumber);
    return extractFunds(policyNumber);
  }

  /**
   * The dividends on the page that {@link #readFunds} left open.
   *
   * @throws RuntimeException when it has no table of them, or one that isn't understood
   */
  public List<DividendRow> readDividends() {
    return rows(DIVIDENDS, "dividend").stream()
        .map(row -> new DividendRow(row.get("fund"), row.get("method"), row.get("payment")))
        .toList();
  }

  /**
   * The purchases, fees and bonuses on that page, in the same way. It shows the latest 10, and 10
   * more at each click: they are loaded until they go back to this date, so older ones may come
   * too.
   */
  public List<FundTransactionRow> readFundTransactions(LocalDate from) {
    List<Map<String, String>> rows = rows(FUND_TRANSACTIONS, "fund transaction");
    JavascriptExecutor js = (JavascriptExecutor) driver;
    for (int clicks = 0; !goBackTo(from, rows); clicks++) {
      if (!Boolean.TRUE.equals(js.executeScript(LOAD_MORE_TRANSACTIONS_JS))) break;
      int shown = rows.size();
      try {
        if (clicks == MAX_LOADS) throw new TimeoutException("still not there");
        rows =
            new WebDriverWait(driver, tableWait)
                .until(d -> {
                  List<Map<String, String>> more = extract(FUND_TRANSACTIONS);
                  return more == null || more.size() <= shown ? null : more;
                });
      } catch (TimeoutException e) {
        // those shown may not go back far enough
        throw new RuntimeException(
            "The older fund transactions didn't come with \"Load More\": page structure may have"
                + " changed.",
            e);
      }
      logger.info("Loaded more: {} fund transaction rows", rows.size());
    }
    return rows.stream()
        .map(row ->
            new FundTransactionRow(
                Integer.parseInt(row.get("table")),
                row.get("typeAndFund"),
                row.get("date"),
                row.get("priceAndUnits"),
                row.get("amount")))
        .toList();
  }

  /** The latest rows come first, but two were seen in the wrong order. */
  private static boolean goBackTo(LocalDate from, List<Map<String, String>> rows) {
    if (rows.isEmpty()) return true;
    LocalDate last = PolicyRows.date(rows.get(rows.size() - 1).get("date"));
    return last != null && last.isBefore(from.minusDays(ORDER_MARGIN_DAYS));
  }

  private List<Map<String, String>> rows(Table table, String what) {
    List<Map<String, String>> rows;
    try {
      // the rows too, as they may come after the titles
      rows =
          new WebDriverWait(driver, tableWait)
              .until(d -> {
                List<Map<String, String>> shown = extract(table);
                return shown == null || shown.isEmpty() ? null : shown;
              });
    } catch (TimeoutException e) {
      rows = extract(table);
    }
    if (rows == null) {
      throw new RuntimeException(
          "The \""
              + table.name()
              + "\" table is missing or can't be understood: page structure may have changed.");
    }
    if (rows.isEmpty()) {
      logger.warn("The page shows no {} after {} seconds", what, tableWait.toSeconds());
    }
    logger.info("Found {} {} rows", rows.size(), what);
    return rows;
  }

  @SuppressWarnings("unchecked")
  private List<Map<String, String>> extract(Table table) {
    return (List<Map<String, String>>)
        ((JavascriptExecutor) driver)
            .executeScript(EXTRACT_ROWS_JS, table.titles(), table.keys(), table.marker());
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

    logger.info("Clicking 'View Policy Details'...");
    String result = (String) js.executeScript(CLICK_VIEW_DETAILS_JS, policyNumber);
    if ("not-found".equals(result)) {
      throw new RuntimeException(
          "Could not find 'View Policy Details' for policy ["
              + policyNumber
              + "]. Verify the policy number matches what is shown on the Great Eastern dashboard.");
    }

    wait.until(ExpectedConditions.urlContains("policy-details-in"));
    logger.info("Policy details page loaded");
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

    logger.info("Found {} fund rows on the policy details page", rows.size());

    return rows.stream()
        .map(row ->
            new FundRow((String) row.get("name"), FundMatcher.price((String) row.get("price"))))
        .toList();
  }
}
