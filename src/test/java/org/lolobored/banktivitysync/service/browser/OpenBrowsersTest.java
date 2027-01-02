package org.lolobored.banktivitysync.service.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class OpenBrowsersTest {

  private final OpenBrowsers browsers = new OpenBrowsers();

  @Test
  void closeAllClosesEveryOpenBrowserEvenIfOneFails() throws Exception {
    WebDriver first = browsers.open(() -> mock(WebDriver.class));
    WebDriver second = browsers.open(() -> mock(WebDriver.class));
    doThrow(new WebDriverException("gone")).when(first).quit();
    doThrow(new WebDriverException("gone")).when(second).quit();

    browsers.closeAll();

    verify(first).quit();
    verify(second).quit();
    assertThat(browsers.isClosing()).isTrue();
  }

  @Test
  void aBrowserIsClosedOnlyOnce() throws Exception {
    WebDriver driver = browsers.open(() -> mock(WebDriver.class));

    browsers.close(driver);
    browsers.closeAll();

    verify(driver, times(1)).quit();
  }

  @Test
  void aBrowserStillStartingIsClosedToo() throws Exception {
    WebDriver slow = mock(WebDriver.class);
    CountDownLatch starting = new CountDownLatch(1);
    Thread opener =
        new Thread(() ->
            browsers.open(() -> {
              starting.countDown();
              try {
                Thread.sleep(300);
              } catch (InterruptedException e) {
                throw new IllegalStateException(e);
              }
              return slow;
            }));
    opener.start();
    assertThat(starting.await(5, TimeUnit.SECONDS)).isTrue();

    browsers.closeAll();

    verify(slow).quit();
    opener.join();
  }

  @Test
  void noBrowserIsOpenedOnceStopping() throws Exception {
    browsers.closeAll();

    assertThatThrownBy(() -> browsers.open(() -> fail("opened")))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void closingTheApplicationClosesTheBrowsers() {
    WebDriver driver = mock(WebDriver.class);
    try (var context = new AnnotationConfigApplicationContext(OpenBrowsers.class)) {
      context.getBean(OpenBrowsers.class).open(() -> driver);
    }

    verify(driver).quit();
  }
}
