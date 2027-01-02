package org.lolobored.banktivitysync.service.scrapers.pages.creditmut;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.openqa.selenium.By;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;

public class CreditMutDownloadPage {

  private static final String DOWNLOAD_URL =
      "https://www.creditmutuel.fr/fr/banque/compte/telechargement.cgi";
  private static final By CSV_RADIO = By.cssSelector("input[id$='csv:DataEntry']");
  private static final By DOWNLOAD_BUTTON = By.cssSelector("a.ei_btn_typ_download");
  private static final String ACCOUNT_CHECKBOX_FMT = "input[id$='F_%d.accountCheckbox:DataEntry']";

  private static final Duration STILL_TIMEOUT = Duration.ofSeconds(10);
  private static final Duration STILL_INTERVAL = Duration.ofMillis(300);

  private final WebDriver driver;
  private final WebDriverWait wait;

  public CreditMutDownloadPage(WebDriver driver, WebDriverWait wait) {
    this.driver = driver;
    this.wait = wait;
  }

  public void navigateToDownload() {
    driver.navigate().to(DOWNLOAD_URL);
  }

  public void selectCsvFormat() {
    wait.until(ExpectedConditions.elementToBeClickable(CSV_RADIO)).click();
  }

  /** Ticks this account and no other. Returns false when there is no such account. */
  public boolean selectOnlyAccount(int index) {
    if (findAccountCheckbox(index) == null) return false;
    WebElement checkbox;
    for (int i = 0; (checkbox = findAccountCheckbox(i)) != null; i++) {
      if (checkbox.isSelected() != (i == index)) waitUntilStill(checkbox).click();
    }
    return true;
  }

  private WebElement findAccountCheckbox(int index) {
    try {
      return driver.findElement(By.cssSelector(String.format(ACCOUNT_CHECKBOX_FMT, index)));
    } catch (NoSuchElementException e) {
      return null;
    }
  }

  public void clickDownload() {
    waitUntilStill(wait.until(ExpectedConditions.elementToBeClickable(DOWNLOAD_BUTTON))).click();
  }

  /** The CSV options slide open above the rest, and a click misses what is moving. */
  private WebElement waitUntilStill(WebElement element) {
    AtomicReference<Point> before = new AtomicReference<>();
    return new WebDriverWait(driver, STILL_TIMEOUT, STILL_INTERVAL)
        .until(d -> {
          Point now = element.getLocation();
          return now.equals(before.getAndSet(now)) ? element : null;
        });
  }
}
