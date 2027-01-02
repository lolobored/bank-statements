package org.lolobored.banktivitysync.service.scrapers.pages.creditmut;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.openqa.selenium.By;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.Point;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.WebDriverWait;

class CreditMutPagesTest {

  private static final String HOME = "https://example.test/fr/banque/comptes-et-contrats.html";

  private final WebDriver driver = mock(WebDriver.class);
  private final WebDriverWait wait =
      new WebDriverWait(driver, Duration.ofMillis(200), Duration.ofMillis(10));
  private final WebElement username = element();
  private final WebElement password = element();
  private final WebElement loginButton = element();
  private final WebElement accept = element();

  @BeforeEach
  void nothingElseIsOnThePage() {
    when(driver.findElement(any(By.class))).thenThrow(new NoSuchElementException("not there"));
  }

  private static WebElement element() {
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(element.isEnabled()).thenReturn(true);
    return element;
  }

  private void onPage(String selector, WebElement element) {
    org.mockito.Mockito.doReturn(element)
        .when(driver)
        .findElement(argThat(by -> by != null && by.toString().contains(selector)));
  }

  private void loginForm() {
    onPage("_userid", username);
    onPage("_pwduser", password);
    onPage("login-submit", loginButton);
  }

  private void cookieBox() {
    onPage("cookieLBmainbuttons", accept);
    doAnswer(
            click -> {
              when(accept.isDisplayed()).thenReturn(false);
              return null;
            })
        .when(accept)
        .click();
  }

  private void login() {
    new CreditMutLoginPage(driver, wait, Duration.ofMillis(50))
        .login("https://example.test/login", "someone", "secret");
  }

  @Test
  void acceptsTheCookiesBeforeLoggingIn() {
    loginForm();
    cookieBox();
    when(driver.getCurrentUrl()).thenReturn(HOME);

    login();

    InOrder order = inOrder(accept, username, password, loginButton);
    order.verify(accept).click();
    order.verify(username).sendKeys("someone");
    order.verify(password).sendKeys("secret");
    order.verify(loginButton).sendKeys(any(CharSequence[].class));
  }

  @Test
  void logsInWithoutACookieBox() {
    loginForm();
    when(driver.getCurrentUrl()).thenReturn(HOME);

    assertThatCode(this::login).doesNotThrowAnyException();

    verify(accept, never()).click();
  }

  @Test
  void waitsForTheConfirmationOnThePhone() {
    loginForm();
    when(driver.getCurrentUrl())
        .thenReturn("https://example.test/fr/banque/validation.aspx")
        .thenReturn("https://example.test/fr/banque/validation.aspx")
        .thenReturn(HOME);

    assertThatCode(this::login).doesNotThrowAnyException();
  }

  @Test
  void failsWhenTheLoginIsNotConfirmed() {
    loginForm();
    when(driver.getCurrentUrl()).thenReturn("https://example.test/fr/banque/validation.aspx");

    assertThatThrownBy(this::login).isInstanceOf(TimeoutException.class);
  }

  private static WebElement checkbox(boolean ticked) {
    WebElement checkbox = element();
    when(checkbox.isSelected()).thenReturn(ticked);
    when(checkbox.getLocation()).thenReturn(new Point(1, 1));
    return checkbox;
  }

  @Test
  void ticksOneAccountAtATimeUntilThereAreNone() {
    WebElement first = checkbox(true);
    WebElement second = checkbox(false);
    onPage("F_0.accountCheckbox:DataEntry", first);
    onPage("F_1.accountCheckbox:DataEntry", second);
    CreditMutDownloadPage page = new CreditMutDownloadPage(driver, wait);

    assertThat(page.selectOnlyAccount(0)).isTrue();
    verify(first, never()).click();
    verify(second, never()).click();

    assertThat(page.selectOnlyAccount(1)).isTrue();
    verify(first).click();
    verify(second).click();

    assertThat(page.selectOnlyAccount(2)).isFalse();
  }

  @Test
  void clicksTheDownloadButtonOnceItStoppedMoving() {
    WebElement button = element();
    when(button.getLocation())
        .thenReturn(new Point(1, 10), new Point(1, 50), new Point(1, 90), new Point(1, 90));
    onPage("ei_btn_typ_download", button);

    new CreditMutDownloadPage(driver, wait).clickDownload();

    InOrder order = inOrder(button);
    order.verify(button, times(4)).getLocation();
    order.verify(button).click();
  }

  @Test
  void waitsForTheCsvChoice() {
    WebElement csv = element();
    when(csv.isEnabled()).thenReturn(false, false, true);
    onPage("csv:DataEntry", csv);

    new CreditMutDownloadPage(driver, wait).selectCsvFormat();

    verify(csv).click();
  }
}
