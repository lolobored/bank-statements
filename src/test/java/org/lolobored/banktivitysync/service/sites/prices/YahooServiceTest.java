package org.lolobored.banktivitysync.service.sites.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;

class YahooServiceTest {

  private final WebDriver driver = mock(WebDriver.class);
  private final YahooService service = new YahooService();

  private SiteResult download(String... tickersAndSymbols) throws Exception {
    Map<String, String> funds = new LinkedHashMap<>();
    for (int i = 0; i < tickersAndSymbols.length; i += 2) {
      funds.put(tickersAndSymbols[i], tickersAndSymbols[i + 1]);
    }
    Site site = new Site();
    site.setName("yahoo");
    site.setFunds(funds);
    return service.download(driver, site, Path.of("unused"), new Wanted(false, true));
  }

  private void stubPrice(String text) {
    WebElement element = mock(WebElement.class);
    when(element.getText()).thenReturn(text);
    when(driver.findElement(any(By.class))).thenReturn(element);
  }

  @Test
  void everyTickerHasItsPriceUnderItsSymbol() throws Exception {
    stubPrice("58.77");

    SiteResult result = download("AAA.SI", "aaa", "BBB.SI", "bbb");

    BigDecimal price = new BigDecimal("58.77");
    assertThat(result.prices())
        .containsExactly(
            new FundPrice("aaa", "AAA.SI", price, LocalDate.now()),
            new FundPrice("bbb", "BBB.SI", price, LocalDate.now()));
    assertThat(result.problems()).isEmpty();
    assertThat(result.statements()).isEmpty();
    verify(driver).get("https://finance.yahoo.com/quote/AAA.SI/");
    verify(driver).get("https://finance.yahoo.com/quote/BBB.SI/");
  }

  @Test
  void thousandsSeparatorsAreIgnored() throws Exception {
    stubPrice("650,000.00");

    assertThat(download("AAA", "aaa").prices().get(0).price()).isEqualByComparingTo("650000");
  }

  @Test
  void aTickerThatFailsDoesNotStopTheOthers() throws Exception {
    stubPrice("10.00");
    doThrow(new WebDriverException("unreachable")).when(driver).get(contains("BAD"));

    SiteResult result = download("BAD", "bad", "AAA", "aaa");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("aaa");
    assertThat(result.problems()).singleElement().asString().contains("BAD", "unreachable");
  }

  @Test
  void aTextThatIsNotAPriceIsAProblem() throws Exception {
    WebElement good = mock(WebElement.class);
    when(good.getText()).thenReturn("10.00");
    WebElement none = mock(WebElement.class);
    when(none.getText()).thenReturn("--");
    when(driver.findElement(any(By.class))).thenReturn(none, good);

    SiteResult result = download("AAA", "aaa", "BBB", "bbb");

    assertThat(result.prices()).extracting(FundPrice::symbol).containsExactly("bbb");
    assertThat(result.problems()).singleElement().asString().contains("AAA");
  }

  @Test
  void theSiteFailsWhenEveryTickerDid() {
    doThrow(new WebDriverException("unreachable")).when(driver).get(any());

    assertThatThrownBy(() -> download("AAA", "aaa", "BBB", "bbb"))
        .hasMessageContaining("AAA")
        .hasMessageContaining("BBB");
  }
}
