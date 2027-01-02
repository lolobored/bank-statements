package org.lolobored.banktivitysync.service.banktivity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

@ExtendWith(OutputCaptureExtension.class)
class WriteGuardTest {

  private final WriteGuard guard = new WriteGuard();

  @Test
  void theShutdownWaitsForTheWriteAndItsRecording(CapturedOutput output) throws Exception {
    List<String> done = new ArrayList<>();
    CountDownLatch writing = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    Thread writer =
        new Thread(() ->
            guard.write(() -> {
              writing.countDown();
              await(finish);
              done.add("written and recorded");
              return null;
            }));
    writer.start();
    await(writing);
    Thread shutdown = new Thread(guard::stop);
    shutdown.start();

    shutdown.join(300);
    assertThat(shutdown.isAlive()).isTrue();
    finish.countDown();
    shutdown.join(5000);

    assertThat(shutdown.isAlive()).isFalse();
    assertThat(done).containsExactly("written and recorded");
    assertThat(output.getErr()).contains("waiting").doesNotContain("Check Banktivity");
  }

  @Test
  void noWriteStartsOnceTheShutdownBegan(CapturedOutput output) {
    AtomicBoolean ran = new AtomicBoolean();

    guard.stop();

    assertThatThrownBy(() -> guard.write(() -> ran.getAndSet(true)))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("interrupted");
    assertThat(ran).isFalse();
    // nothing was being written: nothing to tell
    assertThat(output.getErr()).isEmpty();
  }

  @Test
  void aWriteInsideAnotherRunsEvenIfTheShutdownBeganBetweenThem() {
    String result =
        guard.write(() -> {
          Thread shutdown = new Thread(guard::stop);
          shutdown.start();
          while (!guard.isClosing()) Thread.onSpinWait();
          return guard.write(() -> "inner");
        });

    assertThat(result).isEqualTo("inner");
  }

  @Test
  void aWriteThatFailedIsNotWaitedFor() {
    assertThatThrownBy(() ->
            guard.write(() -> {
              throw new IllegalStateException("refused");
            }))
        .hasMessage("refused");

    long start = System.nanoTime();
    guard.stop();

    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
  }

  @Test
  void theShutdownGivesUpAfterTheLimitAndSaysSo(CapturedOutput output) throws Exception {
    WriteGuard impatient = new WriteGuard(Duration.ofMillis(200));
    CountDownLatch writing = new CountDownLatch(1);
    CountDownLatch finish = new CountDownLatch(1);
    Thread writer =
        new Thread(() ->
            impatient.write(() -> {
              writing.countDown();
              await(finish);
              return null;
            }));
    writer.start();
    await(writing);

    impatient.stop();

    assertThat(output.getErr()).contains("Check Banktivity").contains("import folder");
    finish.countDown();
    writer.join();
  }

  @Test
  void theShutdownOfTheJvmIsWatchedFromTheStart() {
    try (var context = new AnnotationConfigApplicationContext(WriteGuard.class)) {
      WriteGuard bean = context.getBean(WriteGuard.class);

      // only a registered hook can be removed
      assertThat(Runtime.getRuntime().removeShutdownHook(bean.atShutdown)).isTrue();
      bean.atShutdown.run();
      assertThat(bean.isClosing()).isTrue();
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
