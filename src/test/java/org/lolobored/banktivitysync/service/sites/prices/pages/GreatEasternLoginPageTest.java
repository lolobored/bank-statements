package org.lolobored.banktivitysync.service.sites.prices.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.service.otp.OtpGate;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptException;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

/** Selenium puts a failing script's arguments in its message: they must not get out. */
class GreatEasternLoginPageTest {

  private final WebDriver driver =
      mock(
          WebDriver.class,
          withSettings()
              .extraInterfaces(JavascriptExecutor.class)
              .defaultAnswer(RETURNS_DEEP_STUBS));
  private final OtpGate otpGate = mock(OtpGate.class);

  @BeforeEach
  void everythingIsOnThePage() throws Exception {
    WebElement element = mock(WebElement.class);
    when(element.isDisplayed()).thenReturn(true);
    when(element.isEnabled()).thenReturn(true);
    when(driver.findElement(any(By.class))).thenReturn(element);
    when(driver.findElements(any(By.class))).thenReturn(Collections.nCopies(6, element));
    when(driver.getCurrentUrl()).thenReturn("https://example.test/otp");
    when(otpGate.requestOtp(any(), any(), any(), any())).thenReturn("739184");
  }

  /** The script given this argument fails, quoting it as Selenium does. */
  private void failOn(String secret) {
    when(((JavascriptExecutor) driver).executeScript(anyString(), any(Object[].class)))
        .thenAnswer(invocation -> {
          if (Arrays.asList(invocation.getArguments()).contains(secret)) {
            throw new JavascriptException(
                "Command: executeScript {args=[element, " + secret + "]}");
          }
          return null;
        });
  }

  private String failureOfLogin() {
    Throwable thrown =
        catchThrowable(() ->
            new GreatEasternLoginPage(driver, 1, otpGate, "sender", null)
                .login("https://example.test", "invented-user", "invented-password"));
    StringWriter trace = new StringWriter();
    thrown.printStackTrace(new PrintWriter(trace));
    return trace.toString();
  }

  @Test
  void theUsernameIsNotInAFailure() {
    failOn("invented-user");

    assertThat(failureOfLogin())
        .contains("username", "JavascriptException")
        .doesNotContain("invented-user");
  }

  @Test
  void thePasswordIsNotInAFailure() {
    failOn("invented-password");

    assertThat(failureOfLogin())
        .contains("password", "JavascriptException")
        .doesNotContain("invented-password");
  }

  @Test
  void theDigitsOfTheCodeAreNotInAFailure() {
    failOn("7");

    assertThat(failureOfLogin())
        .contains("code", "JavascriptException")
        .doesNotContain("executeScript {args");
  }
}
