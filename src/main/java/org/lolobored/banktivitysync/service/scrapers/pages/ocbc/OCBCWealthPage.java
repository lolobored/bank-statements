package org.lolobored.banktivitysync.service.scrapers.pages.ocbc;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lolobored.banktivitysync.service.investment.ocbc.WealthSource;
import org.openqa.selenium.By;
import org.openqa.selenium.ElementClickInterceptedException;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The Holdings and Transactions tabs of OCBC's Wealth Portfolio. Only reads. */
public class OCBCWealthPage implements WealthSource {

  private static final Logger logger = LoggerFactory.getLogger(OCBCWealthPage.class);

  private static final By HOLDINGS = By.className("HoldingInfo__Category-title");
  private static final By TRANSACTIONS_TAB =
      By.xpath("//button[contains(@class,'TabsBar__btn') and normalize-space()='Transactions']");
  private static final By HOLDINGS_TAB =
      By.xpath("//button[contains(@class,'TabsBar__btn') and normalize-space()='Holdings']");
  private static final By LAST_PRICE = By.xpath("//p[contains(text(),'Last price (')]");
  private static final By UNAVAILABLE =
      By.xpath(
          "//table[contains(@class,'TransactionTable')]"
              + "//tr[contains(.,'Service is temporarily unavailable')]");
  // the first is From, the second To
  private static final By CHOOSE_DATE = By.cssSelector("button[aria-label^='Choose date']");
  private static final By CALENDAR = By.cssSelector("[role='dialog']");
  private static final By PREVIOUS_MONTH = By.cssSelector("button[aria-label='Previous month']");
  private static final By DAYS = By.cssSelector("[role='dialog'] button[role='gridcell']");
  // previous, the page's number, next
  private static final By PAGER_BUTTONS =
      By.xpath("(//table[contains(@class,'TransactionTable')]/following::div[button])[1]/button");

  private static final Pattern MONTH = Pattern.compile("([A-Z][a-z]+ \\d{4})");
  private static final DateTimeFormatter MONTH_FORMAT =
      DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

  private static final Duration CALENDAR_PAUSE = Duration.ofMillis(500);
  private static final Duration SETTLE_PAUSE = Duration.ofMillis(1000);
  private static final Duration PRICES_PAUSE = Duration.ofMillis(1500);
  private static final int ROWS_PER_PAGE = 10;
  private static final int MAX_MONTHS = 12;
  private static final int MAX_PAGES = 50;

  /** Each row as its trade date, title, detail, reference, units, price and amount. */
  private static final String READ_ROWS =
      """
      const text = (cell, selector) => cell?.querySelector(selector)?.textContent ?? '';
      return [...document.querySelectorAll('table.TransactionTable__Table--dpm tbody tr')]
        .map(row => {
          const c = row.cells;
          return [
            text(c[0], '.TransactionTable__Trade-Date--body'),
            text(c[1], '#transaction-description'),
            text(c[1], '.TransactionTable__Description--body'),
            text(c[1], '#transaction-ref'),
            c[2]?.textContent ?? '', c[3]?.textContent ?? '',
            text(c[4], '#transaction-amount')];
        });
      """;

  /**
   * Each holding as its name, the label of a figure and the figure. A name is a title followed by a
   * paragraph; a figure is a title that follows its label.
   */
  private static final String READ_HOLDINGS =
      """
      const found = [];
      let name = '';
      for (const e of document.querySelectorAll('h3')) {
        const before = e.previousElementSibling, after = e.nextElementSibling;
        if (before?.tagName === 'P') {
          found.push([name, before.textContent.trim(), e.textContent.trim()]);
        } else if (after?.tagName === 'P') name = e.textContent.trim();
      }
      return found;
      """;

  private final WebDriver driver;
  private final WebDriverWait wait;

  public OCBCWealthPage(WebDriver driver, WebDriverWait wait) {
    this.driver = driver;
    this.wait = wait;
  }

  /** Returns name, label and figure triples from the Holdings tab, which opens first. */
  @Override
  public List<List<String>> readHoldings(boolean prices) throws InterruptedException {
    wait.until(ExpectedConditions.visibilityOfElementLocated(HOLDINGS));
    if (prices) {
      try {
        wait.until(ExpectedConditions.presenceOfElementLocated(LAST_PRICE));
        // that is the first card: the others are still being filled in
        Thread.sleep(PRICES_PAUSE.toMillis());
      } catch (TimeoutException e) {
        // the transactions can still be read
        logger.warn("OCBC wealth: no holding shows a last price");
      }
    }
    return run(READ_HOLDINGS);
  }

  /**
   * Returns the texts of every row since this date, or since OCBC's oldest one (about 180 days
   * ago): trade date, title, detail, reference, units, price and amount.
   */
  @Override
  public List<List<String>> readTransactions(LocalDate since)
      throws IOException, InterruptedException {
    try {
      return readAllPages(since);
    } catch (TimeoutException | IOException e) {
      logger.warn("Reading OCBC's wealth transactions again: {}", e.getMessage());
      click(() -> driver.findElement(HOLDINGS_TAB));
      wait.until(ExpectedConditions.visibilityOfElementLocated(HOLDINGS));
      return readAllPages(since);
    }
  }

  private List<List<String>> readAllPages(LocalDate since)
      throws IOException, InterruptedException {
    click(() -> driver.findElement(TRANSACTIONS_TAB));
    loadedRows(1, List.of());
    showSince(since);

    List<List<String>> all = new ArrayList<>();
    List<List<String>> previous = List.of();
    for (int page = 1; page <= MAX_PAGES; page++) {
      List<List<String>> rows = loadedRows(page, previous);
      previous = rows;
      all.addAll(rows);
      List<WebElement> buttons = driver.findElements(PAGER_BUTTONS);
      if (buttons.isEmpty()) throw new IOException("The transactions have no page buttons");
      WebElement next = buttons.get(buttons.size() - 1);
      if (!next.isEnabled()) {
        logger.info("OCBC wealth: {} rows on {} pages", all.size(), page);
        return all;
      }
      // a transaction missing here would never be noticed
      if (rows.size() != ROWS_PER_PAGE) {
        throw new IOException("Page " + page + " has " + rows.size() + " transactions");
      }
      click(() -> next);
    }
    throw new IOException("More than " + MAX_PAGES + " pages of transactions");
  }

  /**
   * The rows once they are this page's and no longer change. While a page loads, OCBC shows one row
   * that says so, and has already changed the page's number.
   */
  private List<List<String>> loadedRows(int page, List<List<String>> previous)
      throws IOException, InterruptedException {
    List<List<String>> rows = List.of();
    while (true) {
      List<List<String>> before = rows;
      rows =
          wait.until(d -> {
            if (!d.findElements(UNAVAILABLE).isEmpty()) return List.<List<String>>of();
            List<List<String>> now = run(READ_ROWS);
            boolean loaded =
                !now.isEmpty()
                    && !now.equals(previous)
                    && now.stream().noneMatch(r -> r.get(0).isBlank() || r.get(1).isBlank())
                    && shownPage().equals(String.valueOf(page));
            return loaded ? now : null;
          });
      if (rows.isEmpty()) throw new IOException("OCBC says the service is unavailable");
      if (rows.equals(before)) return rows;
      Thread.sleep(SETTLE_PAUSE.toMillis());
    }
  }

  private String shownPage() {
    List<WebElement> buttons = driver.findElements(PAGER_BUTTONS);
    return buttons.size() == 3 ? buttons.get(1).getText().trim() : "";
  }

  private void showSince(LocalDate since) throws IOException, InterruptedException {
    click(() -> driver.findElement(CHOOSE_DATE));
    wait.until(ExpectedConditions.visibilityOfElementLocated(CALENDAR));
    YearMonth wanted = YearMonth.from(since);
    Thread.sleep(CALENDAR_PAUSE.toMillis());
    for (int i = 0; i < MAX_MONTHS && shownMonth().isAfter(wanted); i++) {
      WebElement previous = driver.findElement(PREVIOUS_MONTH);
      if (!previous.isEnabled()) break;
      previous.click();
      Thread.sleep(CALENDAR_PAUSE.toMillis());
    }
    // OCBC's oldest day when the wanted one is before it
    int from = shownMonth().equals(wanted) ? since.getDayOfMonth() : 1;
    for (WebElement day : driver.findElements(DAYS)) {
      if (day.isEnabled() && Integer.parseInt(day.getText().trim()) >= from) {
        day.click();
        wait.until(ExpectedConditions.invisibilityOfElementLocated(CALENDAR));
        Thread.sleep(SETTLE_PAUSE.toMillis());
        return;
      }
    }
    throw new IOException("No day can be chosen in the calendar for " + since);
  }

  private YearMonth shownMonth() throws IOException {
    String text = driver.findElement(CALENDAR).getText();
    Matcher month = MONTH.matcher(text);
    if (!month.find()) throw new IOException("The calendar shows no month");
    return YearMonth.parse(month.group(1), MONTH_FORMAT);
  }

  /** Tries again while something covers the element, such as the loading screen or the header. */
  private void click(Supplier<WebElement> element) {
    wait.ignoring(ElementClickInterceptedException.class)
        .until(d -> {
          WebElement e = element.get();
          ((JavascriptExecutor) driver)
              .executeScript("arguments[0].scrollIntoView({block: 'center'});", e);
          e.click();
          return true;
        });
  }

  @SuppressWarnings("unchecked")
  private List<List<String>> run(String script) {
    return (List<List<String>>) ((JavascriptExecutor) driver).executeScript(script);
  }
}
