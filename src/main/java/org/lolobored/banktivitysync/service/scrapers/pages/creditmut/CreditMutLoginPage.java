package org.lolobored.banktivitysync.service.scrapers.pages.creditmut;

import java.time.Duration;
import org.openqa.selenium.By;
import org.openqa.selenium.Keys;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.ExpectedConditions;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class CreditMutLoginPage {

  private static final Logger logger = LoggerFactory.getLogger(CreditMutLoginPage.class);

  private static final By USERNAME_FIELD = By.id("_userid");
  private static final By PASSWORD_FIELD = By.id("_pwduser");
  private static final By LOGIN_BUTTON = By.cssSelector("#login-submit > a");
  private static final By COOKIE_BUTTON =
      By.cssSelector("#cookieLBmainbuttons a[data-type='accept']");
  // The accounts page, which only opens once the login is confirmed in the mobile app
  private static final String ACCOUNTS_URL_FRAGMENT = "/comptes-et-contrats";
  private static final Duration COOKIE_TIMEOUT = Duration.ofSeconds(5);

  private final WebDriver driver;
  private final WebDriverWait wait;
  private final Duration cookieTimeout;

  public CreditMutLoginPage(WebDriver driver, WebDriverWait wait) {
    this(driver, wait, COOKIE_TIMEOUT);
  }

  CreditMutLoginPage(WebDriver driver, WebDriverWait wait, Duration cookieTimeout) {
    this.driver = driver;
    this.wait = wait;
    this.cookieTimeout = cookieTimeout;
  }

  public void login(String url, String username, String password) {
    driver.get(url);

    wait.until(ExpectedConditions.visibilityOfElementLocated(USERNAME_FIELD));
    acceptCookiesIfAsked();
    driver.findElement(USERNAME_FIELD).sendKeys(username);

    wait.until(ExpectedConditions.visibilityOfElementLocated(PASSWORD_FIELD));
    driver.findElement(PASSWORD_FIELD).sendKeys(password);

    wait.until(ExpectedConditions.elementToBeClickable(LOGIN_BUTTON));
    driver.findElement(LOGIN_BUTTON).sendKeys(Keys.RETURN);

    logger.info("Credit Mutuel: confirm the login in the mobile app on your phone");
    wait.until(ExpectedConditions.urlContains(ACCOUNTS_URL_FRAGMENT));
    logger.info("Credit Mutuel: login confirmed");
  }

  /** The cookie box covers the login button until it's answered. */
  private void acceptCookiesIfAsked() {
    try {
      new WebDriverWait(driver, cookieTimeout)
          .until(ExpectedConditions.elementToBeClickable(COOKIE_BUTTON))
          .click();
    } catch (TimeoutException e) {
      return;
    }
    wait.until(ExpectedConditions.invisibilityOfElementLocated(COOKIE_BUTTON));
  }
}
