package org.lolobored.banktivitysync.service.sites.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.By;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

class YahooServiceTest {

  /**
   * A browser that, as with Yahoo's page load strategy, returns from a navigation before the page
   * has changed: the old page is still there the next few times it's looked at.
   */
  private static class Browser {
    final WebDriver driver = mock(WebDriver.class);
    final Map<String, String> priceTexts = new HashMap<>();
    final Set<String> unreachable = new HashSet<>();
    final List<String> visited = new ArrayList<>();
    boolean blankNeverLoads;
    private String url = "data:,";
    private String loading;
    private int looks;

    Browser() {
      doAnswer(
              i -> {
                String target = i.getArgument(0);
                visited.add(target);
                if (unreachable.contains(target)) {
                  throw new WebDriverException("unreachable");
                }
                loading = blankNeverLoads && target.equals("about:blank") ? null : target;
                looks = 2;
                return null;
              })
          .when(driver)
          .get(anyString());
      when(driver.getCurrentUrl()).thenAnswer(i -> look());
      when(driver.findElements(any(By.class))).thenAnswer(i -> shown(look()));
      when(driver.findElement(any(By.class)))
          .thenAnswer(i ->
              shown(look()).stream()
                  .findFirst()
                  .orElseThrow(() -> new NoSuchElementException("no price")));
    }

    private String look() {
      if (loading != null && looks-- <= 0) {
        url = loading;
        loading = null;
      }
      return url;
    }

    private List<WebElement> shown(String page) {
      String text = priceTexts.get(page);
      if (text == null) return List.of();
      WebElement element = mock(WebElement.class);
      when(element.getText()).thenReturn(text);
      return List.of(element);
    }

    void price(String ticker, String text) {
      priceTexts.put(page(ticker), text);
    }
  }

  private static String page(String ticker) {
    return "https://finance.yahoo.com/quote/" + ticker + "/";
  }

  private final Browser browser = new Browser();
  private final YahooService service = new YahooService(Duration.ofSeconds(3));

  private SiteResult download(String... tickersAndSymbols) throws Exception {
    Map<String, String> funds = new LinkedHashMap<>();
    for (int i = 0; i < tickersAndSymbols.length; i += 2) {
      funds.put(tickersAndSymbols[i], tickersAndSymbols[i + 1]);
    }
    Site site = new Site();
    site.setName("yahoo");
    site.setFunds(funds);
    return service.download(browser.driver, site, Path.of("unused"), new Wanted(false, true));
  }

  @Test
  void everyTickerHasItsOwnPriceUnderItsSymbol() throws Exception {
    browser.price("AAA.SI", "58.77");
    browser.price("BBB.SI", "1.23");

    SiteResult result = download("AAA.SI", "aaa", "BBB.SI", "bbb");

    assertThat(result.prices())
        .containsExactly(
            new FundPrice("aaa", "AAA.SI", new BigDecimal("58.77"), LocalDate.now()),
            new FundPrice("bbb", "BBB.SI", new BigDecimal("1.23"), LocalDate.now()));
    assertThat(result.problems()).isEmpty();
    assertThat(result.statements()).isEmpty();
    assertThat(browser.visited).containsExactly(page("AAA.SI"), "about:blank", page("BBB.SI"));
  }

  @Test
  void thousandsSeparatorsAreIgnored() throws Exception {
    browser.price("AAA", "650,000.00");

    assertThat(download("AAA", "aaa").prices().get(0).price()).isEqualByComparingTo("650000");
  }

  @Test
  void aTickerWithoutAPriceNeverGetsThePreviousOne() throws Exception {
    browser.price("AAA", "58.77");
    browser.price("CCC", "2.00");

    SiteResult result = download("AAA", "aaa", "BBB", "bbb", "CCC", "ccc");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("aaa", "ccc");
    assertThat(result.problems()).singleElement().asString().startsWith("BBB: ");
  }

  @Test
  void whenTheOldPageStaysTheNextTickerHasNoPrice() throws Exception {
    browser.price("AAA", "58.77");
    browser.price("BBB", "1.23");
    browser.blankNeverLoads = true;

    SiteResult result = download("AAA", "aaa", "BBB", "bbb");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("aaa");
    assertThat(result.problems()).singleElement().asString().startsWith("BBB: ");
    assertThat(browser.visited).doesNotContain(page("BBB"));
  }

  @Test
  void aTickerThatFailsDoesNotStopTheOthers() throws Exception {
    browser.price("AAA", "10.00");
    browser.unreachable.add(page("BAD"));

    SiteResult result = download("BAD", "bad", "AAA", "aaa");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("aaa");
    assertThat(result.problems()).singleElement().asString().contains("BAD", "unreachable");
  }

  @Test
  void aTextThatIsNotAPriceIsAProblem() throws Exception {
    browser.price("AAA", "--");
    browser.price("BBB", "10.00");

    SiteResult result = download("AAA", "aaa", "BBB", "bbb");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("bbb");
    assertThat(result.problems()).singleElement().asString().contains("AAA");
  }

  @Test
  void theSiteFailsWhenEveryTickerDid() {
    browser.unreachable.add(page("AAA"));
    browser.unreachable.add(page("BBB"));

    assertThatThrownBy(() -> download("AAA", "aaa", "BBB", "bbb"))
        .hasMessageContaining("AAA")
        .hasMessageContaining("BBB");
  }

  @Test
  void onlyTheFirstLineOfSeleniumsMessageIsReported() throws Exception {
    browser.price("AAA", "10.00");

    SiteResult result = download("BBB", "bbb", "AAA", "aaa");

    assertThat(result.problems())
        .singleElement()
        .asString()
        .startsWith("BBB: Expected condition failed")
        .doesNotContain("\n", "Build info");
  }
}
