package org.lolobored.banktivitysync.service.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
    AtomicReference<Exception> refused = new AtomicReference<>();
    Thread opener =
        new Thread(() -> {
          try {
            browsers.open(() -> {
              starting.countDown();
              sleep();
              return slow;
            });
          } catch (IllegalStateException e) {
            refused.set(e);
          }
        });
    opener.start();
    assertThat(starting.await(5, TimeUnit.SECONDS)).isTrue();

    browsers.closeAll();

    verify(slow).quit();
    opener.join();
    assertThat(refused.get()).hasMessage("Run interrupted");
  }

  @Test
  void aBrowserBeingClosedElsewhereIsWaitedFor() throws Exception {
    WebDriver driver = browsers.open(() -> mock(WebDriver.class));
    CountDownLatch quitting = new CountDownLatch(1);
    AtomicBoolean quit = new AtomicBoolean();
    doAnswer(
            invocation -> {
              quitting.countDown();
              sleep();
              quit.set(true);
              return null;
            })
        .when(driver)
        .quit();
    Thread closer = new Thread(() -> browsers.close(driver));
    closer.start();
    assertThat(quitting.await(5, TimeUnit.SECONDS)).isTrue();

    browsers.closeAll();

    assertThat(quit).isTrue();
    closer.join();
  }

  @Test
  void aBrowserThatStartedAfterTheShutdownBeganIsClosedAtOnce() {
    WebDriver late = mock(WebDriver.class);

    assertThatThrownBy(() ->
            browsers.open(() -> {
              browsers.atShutdown.run();
              return late;
            }))
        .hasMessage("Run interrupted");

    verify(late).quit();
  }

  @Test
  void theShutdownOfTheJvmIsWatchedFromTheStart() {
    try (var context = new AnnotationConfigApplicationContext(OpenBrowsers.class)) {
      OpenBrowsers bean = context.getBean(OpenBrowsers.class);

      // only a registered hook can be removed
      assertThat(Runtime.getRuntime().removeShutdownHook(bean.atShutdown)).isTrue();
      assertThat(bean.isClosing()).isFalse();
      bean.atShutdown.run();
      assertThat(bean.isClosing()).isTrue();
    }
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

  private static void sleep() {
    try {
      Thread.sleep(300);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
