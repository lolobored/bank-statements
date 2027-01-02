package org.lolobored.banktivitysync.service.otp;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OtpGate {

  private static final Logger logger = LoggerFactory.getLogger(OtpGate.class);

  // Only one provider at a time may prompt for an OTP on the console, so it is clear which code to
  // enter. Messages and files are read without it: a provider queuing behind another one could
  // miss its own SMS, which is only searched MESSAGES_LOOKBACK back.
  private final Semaphore consoleSemaphore = new Semaphore(1);

  // false = read from stdin (default, bash mode); true = poll a file (claude/automation mode)
  private boolean fileMode = false;

  /**
   * How far back to look for the SMS: it is usually sent as soon as the credentials are submitted,
   * which can be a few seconds before the OTP page is detected and the code is requested.
   */
  static final Duration MESSAGES_LOOKBACK = Duration.ofMinutes(2);

  // When set, codes are read from the macOS Messages database before falling back to stdin/file
  private MessagesOtpReader messagesReader;
  private Duration messagesTimeout;
  private Duration messagesPollInterval;

  public void setFileMode(boolean fileMode) {
    this.fileMode = fileMode;
  }

  /**
   * Reads codes from the Messages database: polls for up to {@code timeout}, then falls back to the
   * console or file mode.
   */
  public void setMessagesMode(MessagesOtpReader reader, Duration timeout, Duration pollInterval) {
    this.messagesReader = reader;
    this.messagesTimeout = timeout;
    this.messagesPollInterval = pollInterval;
  }

  /**
   * @param smsSender sender of the provider's OTP SMS as shown in Messages (e.g. {@code GE-LIFE});
   *     null if unknown, in which case Messages is not searched
   * @param smsKeyword text the OTP SMS contains, to skip other messages from the same sender; null
   *     to accept any message from the sender
   */
  public String requestOtp(String providerName, Path otpFile, String smsSender, String smsKeyword)
      throws InterruptedException {
    if (messagesReader != null) {
      if (!messagesReader.isReadable()) {
        logger.warn(
            "[{}] Cannot read the Messages database — grant Full Disk Access to your terminal"
                + " (System Settings → Privacy & Security → Full Disk Access)",
            providerName);
      } else if (smsSender == null || smsSender.isBlank()) {
        logger.warn(
            "[{}] No otpSender configured — cannot read the OTP from Messages", providerName);
      } else {
        Optional<String> code = readFromMessages(providerName, smsSender, smsKeyword);
        if (code.isPresent()) {
          return code.get();
        }
      }
    }
    if (fileMode) {
      return readFromFile(providerName, otpFile);
    }
    consoleSemaphore.acquire();
    try {
      return readFromConsole(providerName);
    } finally {
      consoleSemaphore.release();
    }
  }

  private Optional<String> readFromMessages(
      String providerName, String smsSender, String smsKeyword) throws InterruptedException {
    Instant since = Instant.now().minus(MESSAGES_LOOKBACK);
    Instant deadline = Instant.now().plus(messagesTimeout);
    logger.info(
        "[{}] Waiting up to {}s for the OTP SMS from [{}] in Messages...",
        providerName,
        messagesTimeout.toSeconds(),
        smsSender);
    while (true) {
      Optional<String> code = messagesReader.findCode(smsSender, smsKeyword, since);
      if (code.isPresent()) {
        logger.info("[{}] OTP code read from Messages", providerName);
        return code;
      }
      if (!Instant.now().isBefore(deadline)) {
        logger.warn("[{}] No OTP SMS from [{}] found in Messages", providerName, smsSender);
        return Optional.empty();
      }
      Thread.sleep(messagesPollInterval.toMillis());
    }
  }

  private String readFromConsole(String providerName) throws InterruptedException {
    try {
      System.out.println();
      System.out.println(">>> " + providerName + " SMS OTP required — enter code and press Enter:");
      System.out.print(">>> OTP: ");
      System.out.flush();
      BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
      String code = reader.readLine();
      if (code == null || code.isBlank()) {
        throw new RuntimeException("No OTP entered for " + providerName);
      }
      return code.trim();
    } catch (java.io.IOException e) {
      throw new RuntimeException("Failed to read OTP from console for " + providerName, e);
    }
  }

  private String readFromFile(String providerName, Path otpFile) throws InterruptedException {
    try {
      Files.deleteIfExists(otpFile);
    } catch (Exception ignored) {
    }
    logger.info("=== {} SMS OTP required ===", providerName);
    logger.info("Write your 6-digit code to: {}", otpFile);
    logger.info("  e.g.  echo 123456 > {}", otpFile);
    logger.info("==========================");
    while (true) {
      if (Files.exists(otpFile)) {
        try {
          String code = Files.readString(otpFile).trim();
          Files.deleteIfExists(otpFile);
          logger.info("[{}] OTP code read", providerName);
          return code;
        } catch (Exception e) {
          logger.warn("[{}] Could not read OTP file, retrying: {}", providerName, e.getMessage());
        }
      }
      Thread.sleep(1000);
    }
  }
}
