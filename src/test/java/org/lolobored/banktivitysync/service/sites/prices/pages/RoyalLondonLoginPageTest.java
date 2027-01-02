package org.lolobored.banktivitysync.service.sites.prices.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.service.otp.OtpGate;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.TimeoutException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/** After the code, the site shows none, one or both of two more pages before the account. */
class RoyalLondonLoginPageTest {

  private enum Shown {
    CODE("https://auth.example.test/login"),
    REMEMBER("https://auth.example.test/login"),
    CHOICE("https://example.test/login-choice"),
    ACCOUNT("https://eservice.royallondon.com/EService/home");

    private final String url;

    Shown(String url) {
      this.url = url;
    }
  }

  private final WebDriver driver =
      mock(
          WebDriver.class,
          withSettings()
              .extraInterfaces(JavascriptExecutor.class)
              .defaultAnswer(RETURNS_DEEP_STUBS));
  private final OtpGate otpGate = mock(OtpGate.class);
  private final Deque<Shown> pages = new ArrayDeque<>();
  private final List<Shown> accepted = new ArrayList<>();

  @BeforeEach
  void aSiteThatMovesOnWhenItsButtonIsClicked() throws Exception {
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(element.isEnabled()).thenReturn(true);
    WebElement continueButton = mock(WebElement.class);
    when(continueButton.isDisplayed()).thenReturn(true);
    when(continueButton.isEnabled()).thenReturn(true);
    doAnswer(invocation -> moveOn()).when(continueButton).click();

    when(driver.getCurrentUrl()).thenAnswer(invocation -> pages.peek().url);
    when(driver.findElement(any(By.class)))
        .thenAnswer(invocation -> {
          String locator = invocation.getArgument(0).toString();
          if (locator.contains("Remember my device") && pages.peek() != Shown.REMEMBER) {
            throw new NoSuchElementException(locator);
          }
          return locator.contains("'Continue'") ? continueButton : element;
        });
    // the first click sends the credentials, whose page isn't modelled
    boolean[] credentialsSent = {false};
    when(((JavascriptExecutor) driver).executeScript(anyString(), any(Object[].class)))
        .thenAnswer(invocation -> {
          if (!invocation.getArgument(0).toString().contains("click")) return null;
          if (credentialsSent[0]) moveOn();
          credentialsSent[0] = true;
          return null;
        });
    when(otpGate.requestOtp(any(), any(), any(), any())).thenReturn("739184");
  }

  private Object moveOn() {
    accepted.add(pages.poll());
    return null;
  }

  private void login(Shown... shown) throws InterruptedException {
    pages.addAll(List.of(shown));
    new RoyalLondonLoginPage(driver, 1, otpGate, "sender", null)
        .login("https://example.test", "invented-user", "invented-password");
  }

  @Test
  void theAccountIsNotKeptWaitingForPagesThatDoNotCome() throws Exception {
    long start = System.nanoTime();

    login(Shown.CODE, Shown.ACCOUNT);

    assertThat(accepted).containsExactly(Shown.CODE);
    // dismissing the cookie banner takes 2 seconds
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(8));
  }

  @Test
  void bothPagesAreAccepted() throws Exception {
    login(Shown.CODE, Shown.REMEMBER, Shown.CHOICE, Shown.ACCOUNT);

    assertThat(accepted).containsExactly(Shown.CODE, Shown.REMEMBER, Shown.CHOICE);
  }

  @Test
  void eitherPageCanComeAlone() throws Exception {
    login(Shown.CODE, Shown.CHOICE, Shown.ACCOUNT);

    assertThat(accepted).containsExactly(Shown.CODE, Shown.CHOICE);
  }

  @Test
  void theDeviceCanBeRememberedWithoutAChoice() throws Exception {
    login(Shown.CODE, Shown.REMEMBER, Shown.ACCOUNT);

    assertThat(accepted).containsExactly(Shown.CODE, Shown.REMEMBER);
  }

  @Test
  void aLoginThatNeverReachesTheAccountFails() {
    assertThatThrownBy(() -> login(Shown.CODE, Shown.CODE)).isInstanceOf(TimeoutException.class);
  }
}
