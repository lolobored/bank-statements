package org.lolobored.banktivitysync.service.browser;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** The browsers currently open, so that all of them are closed when the run is interrupted. */
@Component
public class OpenBrowsers {

  private static final Logger logger = LoggerFactory.getLogger(OpenBrowsers.class);

  private static final Duration OPENING_TIMEOUT = Duration.ofSeconds(20);

  private final Set<WebDriver> drivers = ConcurrentHashMap.newKeySet();
  private volatile boolean closing;
  private int opening;

  /** Opens a browser and tracks it until {@link #close}; refused once the run is being stopped. */
  public WebDriver open(Supplier<WebDriver> browser) {
    synchronized (this) {
      if (closing) {
        throw new IllegalStateException("Run interrupted");
      }
      opening++;
    }
    try {
      WebDriver driver = browser.get();
      drivers.add(driver);
      return driver;
    } finally {
      synchronized (this) {
        opening--;
        notifyAll();
      }
    }
  }

  /** Closes the browser, unless it already was. */
  public void close(WebDriver driver) {
    if (drivers.remove(driver)) {
      driver.quit();
    }
  }

  /** Whether the application is stopping, e.g. after Ctrl-C. */
  public boolean isClosing() {
    return closing;
  }

  /**
   * Called by Spring's shutdown hook. Waits for the browsers still starting: their processes
   * already run, but can only be closed once Selenium is connected to them.
   */
  @PreDestroy
  public void closeAll() throws InterruptedException {
    synchronized (this) {
      closing = true;
      long deadline = System.nanoTime() + OPENING_TIMEOUT.toNanos();
      while (opening > 0) {
        long remainingMillis = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
        if (remainingMillis <= 0) {
          logger.warn("{} browsers still starting were left open", opening);
          break;
        }
        wait(remainingMillis);
      }
    }
    for (WebDriver driver : drivers) {
      try {
        close(driver);
      } catch (Exception e) {
        logger.warn("Could not close a browser: {}", e.getMessage());
      }
    }
  }
}
