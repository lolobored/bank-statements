package org.lolobored.banktivitysync.service.scrapers.pages.ocbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.WebDriverWait;

class OCBCWealthPageTest {

  private static final List<List<String>> HOLDINGS =
      List.of(List.of("Example Fund", "Last price (SGD)", "1.5"));

  private final WebDriver driver =
      mock(WebDriver.class, withSettings().extraInterfaces(JavascriptExecutor.class));
  private final JavascriptExecutor js = (JavascriptExecutor) driver;
  private final OCBCWealthPage page =
      new OCBCWealthPage(driver, new WebDriverWait(driver, Duration.ofSeconds(1)));

  @BeforeEach
  void everythingIsOnThePage() {
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(driver.findElement(any(By.class))).thenReturn(element);
    when(js.executeScript(anyString(), any(Object[].class))).thenReturn(HOLDINGS);
  }

  /** In milliseconds. */
  private long reading(boolean prices) throws Exception {
    long start = System.nanoTime();
    assertThat(page.readHoldings(prices)).isEqualTo(HOLDINGS);
    return Duration.ofNanos(System.nanoTime() - start).toMillis();
  }

  @Test
  void theOtherCardsGetTimeToShowTheirPrices() throws Exception {
    assertThat(reading(true)).isGreaterThanOrEqualTo(1500);
  }

  @Test
  void nothingIsWaitedForWithoutPrices() throws Exception {
    assertThat(reading(false)).isLessThan(1000);
  }

  @Test
  void aPageWithoutPricesIsStillRead() throws Exception {
    when(driver.findElement(argThat(by -> by != null && by.toString().contains("Last price"))))
        .thenThrow(new NoSuchElementException("none"));

    reading(true);
  }

  @Test
  void anInterruptionWhileWaitingStopsTheReading() {
    Thread.currentThread().interrupt();
    try {
      assertThatThrownBy(() -> page.readHoldings(true)).isInstanceOf(InterruptedException.class);
    } finally {
      Thread.interrupted();
    }
    verify(js, never()).executeScript(anyString(), any(Object[].class));
  }
}
