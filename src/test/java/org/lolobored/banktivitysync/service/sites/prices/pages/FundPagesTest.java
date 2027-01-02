package org.lolobored.banktivitysync.service.sites.prices.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/** What the fund pages make of what their scripts return; the scripts need a real page. */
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

    List<FundRow> rows = new RoyalLondonFundPage(driver, 1).readFunds("222");

    assertThat(rows)
        .containsExactly(
            new FundRow("Fund A", new BigDecimal("1.234568")), new FundRow("Fund B", null));
  }

  @Test
  void royalLondonWaitsForARealPrice() {
    when(js.executeScript(anyString(), any(Object[].class)))
        .thenReturn(Map.of("funds", List.of(row("Fund A", null))));

    assertThatThrownBy(() -> new RoyalLondonFundPage(driver, 1).readFunds("222"))
        .isInstanceOf(TimeoutException.class);
  }
}
