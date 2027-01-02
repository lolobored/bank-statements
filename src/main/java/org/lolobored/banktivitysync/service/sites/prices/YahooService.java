package org.lolobored.banktivitysync.service.sites.prices;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Yahoo Finance's public quote pages, one per ticker. */
@Service
public class YahooService implements SiteService {

  private static final Logger logger = LoggerFactory.getLogger(YahooService.class);

  private static final String PRICE_SELECTOR = "[data-testid='qsp-price']";
  private static final String BLANK = "about:blank";
  private static final Duration PRICE_TIMEOUT = Duration.ofSeconds(30);

  private final Duration timeout;

  public YahooService() {
    this(PRICE_TIMEOUT);
  }

  YahooService(Duration timeout) {
    this.timeout = timeout;
  }

  /**
   * @throws IllegalStateException when no ticker could be read
   */
  @Override
  public SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted) {
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    // a new browser has no page to leave
    boolean leavePage = false;
    for (Map.Entry<String, String> fund : site.getFunds().entrySet()) {
      String ticker = fund.getKey();
      logger.info("Fetching Yahoo Finance quote for [{}]", ticker);
      try {
        if (leavePage) {
          leavePage(driver);
        }
        leavePage = true;
        driver.get("https://finance.yahoo.com/quote/" + ticker + "/");

        WebElement priceEl =
            new WebDriverWait(driver, timeout)
                .until(ExpectedConditions.presenceOfElementLocated(By.cssSelector(PRICE_SELECTOR)));

        String text = priceEl.getText();
        BigDecimal price = FundMatcher.price(text);
        if (price == null || price.signum() <= 0) {
          problems.add(ticker + ": no price on the page, which shows [" + text + "]");
          continue;
        }
        logger.info("  {} {}", ticker, price.toPlainString());
        prices.add(new FundPrice(fund.getValue(), ticker, price, LocalDate.now()));
      } catch (RuntimeException e) {
        logger.warn("Could not read [{}]", ticker, e);
        problems.add(ticker + ": " + firstLine(e));
      }
    }
    if (prices.isEmpty() && !problems.isEmpty()) {
      throw new IllegalStateException("No price could be read: " + String.join("; ", problems));
    }
    return new SiteResult(List.of(), prices, problems);
  }

  /** Selenium's messages go on with the build, the system and the browser. */
  private static String firstLine(Exception e) {
    return String.valueOf(e.getMessage()).lines().findFirst().orElse("");
  }

  /**
   * A navigation returns before the page has changed, so the previous ticker's price could be read
   * as the next one's.
   *
   * @throws org.openqa.selenium.TimeoutException when the page doesn't go away
   */
  private void leavePage(WebDriver driver) {
    driver.get(BLANK);
    new WebDriverWait(driver, timeout)
        .until(d ->
            BLANK.equals(d.getCurrentUrl())
                && d.findElements(By.cssSelector(PRICE_SELECTOR)).isEmpty());
  }
}
