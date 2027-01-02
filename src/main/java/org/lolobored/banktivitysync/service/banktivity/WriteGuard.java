package org.lolobored.banktivitysync.service.banktivity;

import jakarta.annotation.PostConstruct;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Lets a write to Banktivity that has started finish, and be recorded for undo, when the program is
 * stopped, e.g. by Ctrl-C. No other write starts after that.
 */
@Component
public class WriteGuard {

  public static final String INTERRUPTED = "The run was interrupted";

  private static final Duration LIMIT = Duration.ofSeconds(120);

  /** A write, with whatever has to be done before the program may stop. */
  @FunctionalInterface
  public interface Write<T, E extends Exception> {
    T run() throws E;
  }

  private final Duration limit;
  // set on the thread that is writing, so that a write within its write isn't a new one
  private final ThreadLocal<Boolean> inWrite = new ThreadLocal<>();
  private int writing;
  private volatile boolean closing;

  final Thread atShutdown = new Thread(this::stop);

  public WriteGuard() {
    this(LIMIT);
  }

  WriteGuard(Duration limit) {
    this.limit = limit;
  }

  @PostConstruct
  void watchShutdown() {
    Runtime.getRuntime().addShutdownHook(atShutdown);
  }

  /**
   * @throws BanktivityException without running the action, once the program is stopping
   */
  public <T, E extends Exception> T write(Write<T, E> action) throws E {
    if (inWrite.get() != null) return action.run();
    synchronized (this) {
      if (closing) throw new BanktivityException(INTERRUPTED);
      writing++;
    }
    inWrite.set(true);
    try {
      return action.run();
    } finally {
      inWrite.remove();
      synchronized (this) {
        writing--;
        notifyAll();
      }
    }
  }

  /**
   * Refuses new writes and waits for those in progress. Speaks on System.err, as logging may
   * already be stopped.
   */
  public synchronized void stop() {
    closing = true;
    if (writing == 0) return;
    System.err.println(
        "Interrupted: waiting for Banktivity to finish writing. Nothing more will be written.");
    long deadline = System.nanoTime() + limit.toNanos();
    try {
      while (writing > 0) {
        long remainingMillis = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
        if (remainingMillis <= 0) {
          System.err.println(
              "Banktivity didn't finish writing in time. Check Banktivity: the copy of the vault"
                  + " made before an import is in the import folder (banktivity-imports).");
          return;
        }
        wait(remainingMillis);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  public boolean isClosing() {
    return closing;
  }
}
