package org.lolobored.banktivitysync.service.otp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OtpGateTest {

  @TempDir Path tempDir;

  /** Answers with a code on the given poll, and records what it was asked. */
  static class FakeReader extends MessagesOtpReader {
    final List<String> senders = new ArrayList<>();
    final List<String> keywords = new ArrayList<>();
    final List<Instant> sinces = new ArrayList<>();
    private final int answerOnPoll;
    boolean readable = true;
    private int polls;

    FakeReader(int answerOnPoll) {
      super(Path.of("/nonexistent"));
      this.answerOnPoll = answerOnPoll;
    }

    @Override
    public boolean isReadable() {
      return readable;
    }

    @Override
    public Optional<String> findCode(String sender, String keyword, Instant since) {
      senders.add(sender);
      keywords.add(keyword);
      sinces.add(since);
      return ++polls == answerOnPoll ? Optional.of("123456") : Optional.empty();
    }
  }

  @Test
  void messagesModeReturnsCodeFromProviderSender() throws Exception {
    FakeReader reader = new FakeReader(3);
    OtpGate gate = new OtpGate();
    gate.setMessagesMode(reader, Duration.ofSeconds(5), Duration.ofMillis(10));

    String code = gate.requestOtp("Great Eastern", tempDir.resolve("ge.txt"), "GE-LIFE", null);

    assertThat(code).isEqualTo("123456");
    assertThat(reader.senders).containsOnly("GE-LIFE");
  }

  @Test
  void messagesModePassesTheProviderKeywordToTheReader() throws Exception {
    FakeReader reader = new FakeReader(1);
    OtpGate gate = new OtpGate();
    gate.setMessagesMode(reader, Duration.ofSeconds(5), Duration.ofMillis(10));

    gate.requestOtp(
        "Royal London", tempDir.resolve("rl.txt"), "Likely-SCAM", "one-time security code");

    assertThat(reader.senders).containsOnly("Likely-SCAM");
    assertThat(reader.keywords).containsOnly("one-time security code");
  }

  @Test
  void anSmsCountsOnceTheRunStartedEvenBeforeTheRequest() throws Exception {
    FakeReader reader = new FakeReader(1);
    OtpGate gate = new OtpGate();
    Instant before = Instant.now();
    gate.setMessagesMode(reader, Duration.ofSeconds(5), Duration.ofMillis(10));
    Instant started = Instant.now();
    Thread.sleep(20);

    gate.requestOtp("Great Eastern", tempDir.resolve("ge.txt"), "GE-LIFE", null);

    // one of an earlier run, a minute ago, would be refused by the site
    assertThat(reader.sinces.get(0)).isBetween(before, started);
  }

  @Test
  void messagesModeFallsBackToFileWhenNoSmsArrives() throws Exception {
    Path otpFile = tempDir.resolve("ge.txt");
    OtpGate gate = new OtpGate();
    gate.setFileMode(true);
    gate.setMessagesMode(
        new FakeReader(Integer.MAX_VALUE), Duration.ofMillis(50), Duration.ofMillis(10));
    Thread writer =
        new Thread(() -> {
          try {
            Thread.sleep(300);
            java.nio.file.Files.writeString(otpFile, "987654\n");
          } catch (Exception ignored) {
          }
        });
    writer.start();

    assertThat(gate.requestOtp("Great Eastern", otpFile, "GE-LIFE", null)).isEqualTo("987654");
    writer.join();
  }

  @Test
  void messagesModeWithoutSenderSkipsMessages() throws Exception {
    Path otpFile = tempDir.resolve("rl.txt");
    FakeReader reader = new FakeReader(1);
    OtpGate gate = new OtpGate();
    gate.setFileMode(true);
    gate.setMessagesMode(reader, Duration.ofSeconds(5), Duration.ofMillis(10));

    // the file is deleted before polling starts, so write it shortly after
    Thread writer =
        new Thread(() -> {
          try {
            Thread.sleep(300);
            java.nio.file.Files.writeString(otpFile, "111222");
          } catch (Exception ignored) {
          }
        });
    writer.start();

    assertThat(gate.requestOtp("Royal London", otpFile, null, null)).isEqualTo("111222");
    assertThat(reader.senders).isEmpty();
    writer.join();
  }

  @Test
  void unreadableMessagesDatabaseFallsBackWithoutWaiting() throws Exception {
    Path otpFile = tempDir.resolve("ge.txt");
    FakeReader reader = new FakeReader(1);
    reader.readable = false;
    OtpGate gate = new OtpGate();
    gate.setFileMode(true);
    gate.setMessagesMode(reader, Duration.ofSeconds(30), Duration.ofMillis(10));
    Thread writer =
        new Thread(() -> {
          try {
            Thread.sleep(300);
            java.nio.file.Files.writeString(otpFile, "333444");
          } catch (Exception ignored) {
          }
        });
    writer.start();
    long start = System.nanoTime();

    assertThat(gate.requestOtp("Great Eastern", otpFile, "GE-LIFE", null)).isEqualTo("333444");
    assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    assertThat(reader.senders).isEmpty();
    writer.join();
  }

  @Test
  void providersWaitForTheirSmsIndependently() throws Exception {
    // Great Eastern's SMS only arrives once Royal London has asked for its own
    CountDownLatch greatEasternWaiting = new CountDownLatch(1);
    CountDownLatch royalLondonAsked = new CountDownLatch(1);
    MessagesOtpReader reader =
        new MessagesOtpReader(Path.of("/nonexistent")) {
          @Override
          public boolean isReadable() {
            return true;
          }

          @Override
          public Optional<String> findCode(String sender, String keyword, Instant since) {
            if (sender.equals("Likely-SCAM")) {
              royalLondonAsked.countDown();
              return Optional.of("222222");
            }
            greatEasternWaiting.countDown();
            return royalLondonAsked.getCount() == 0 ? Optional.of("111111") : Optional.empty();
          }
        };
    OtpGate gate = new OtpGate();
    gate.setFileMode(true);
    gate.setMessagesMode(reader, Duration.ofSeconds(30), Duration.ofMillis(10));

    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      Future<String> greatEastern =
          executor.submit(
              () -> gate.requestOtp("Great Eastern", tempDir.resolve("ge.txt"), "GE-LIFE", null));
      assertThat(greatEasternWaiting.await(5, TimeUnit.SECONDS)).isTrue();
      Future<String> royalLondon =
          executor.submit(() ->
              gate.requestOtp("Royal London", tempDir.resolve("rl.txt"), "Likely-SCAM", null));

      assertThat(royalLondon.get(5, TimeUnit.SECONDS)).isEqualTo("222222");
      assertThat(greatEastern.get(5, TimeUnit.SECONDS)).isEqualTo("111111");
    } finally {
      executor.shutdownNow();
    }
  }
}
