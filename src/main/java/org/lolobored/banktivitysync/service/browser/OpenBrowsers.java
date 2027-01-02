package org.lolobored.banktivitysync.service.browser;

import jakarta.annotation.PostConstruct;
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

  // how long the shutdown waits for browsers that are starting or closing
  private static final Duration TIMEOUT = Duration.ofSeconds(20);

  private final Set<WebDriver> drivers = ConcurrentHashMap.newKeySet();
  private volatile boolean closing;
  private int opening;
  private int quitting;

  /** Only sets the flag: Spring reaches {@link #closeAll} some time after the shutdown began. */
  final Thread atShutdown = new Thread(() -> closing = true);

  @PostConstruct
  void watchShutdown() {
    Runtime.getRuntime().addShutdownHook(atShutdown);
  }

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
      if (closing) {
        // closeAll may have given up waiting for this one
        close(driver);
        throw new IllegalStateException("Run interrupted");
      }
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
    synchronized (this) {
      if (!drivers.remove(driver)) return;
      quitting++;
    }
    try {
      driver.quit();
    } finally {
      synchronized (this) {
        quitting--;
        notifyAll();
      }
    }
  }

  /** Whether the application is stopping, e.g. after Ctrl-C. */
  public boolean isClosing() {
    return closing;
  }

  /**
   * Called by Spring's shutdown hook. Waits for the browsers still starting, as their processes
   * already run but can only be closed once Selenium is connected to them, and for those another
   * thread is closing, as the JVM would stop in the middle of it.
   */
  @PreDestroy
  public void closeAll() throws InterruptedException {
    closing = true;
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    synchronized (this) {
      while (opening > 0 && waitUntil(deadline)) {}
      if (opening > 0) logger.warn("{} browsers still starting were left open", opening);
    }
    for (WebDriver driver : drivers) {
      try {
        close(driver);
      } catch (Exception e) {
        logger.warn("Could not close a browser: {}", e.getMessage());
      }
    }
    synchronized (this) {
      while (quitting > 0 && waitUntil(deadline)) {}
      if (quitting > 0) logger.warn("{} browsers may have been left open", quitting);
    }
  }

  /** Waits to be notified, and returns false without waiting once the deadline has passed. */
  private synchronized boolean waitUntil(long deadline) throws InterruptedException {
    long remainingMillis = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
    if (remainingMillis <= 0) return false;
    wait(remainingMillis);
    return true;
  }
}
