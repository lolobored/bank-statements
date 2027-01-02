package org.lolobored.banktivitysync.service.otp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessagesOtpReaderTest {

  @TempDir Path tempDir;
  private Path db;
  private long nextRowId = 1;

  @BeforeEach
  void createMessagesDb() throws Exception {
    db = tempDir.resolve("chat.db");
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
        Statement s = c.createStatement()) {
      s.execute("CREATE TABLE handle (ROWID INTEGER PRIMARY KEY, id TEXT NOT NULL)");
      s.execute(
          "CREATE TABLE message (ROWID INTEGER PRIMARY KEY, text TEXT, attributedBody BLOB,"
              + " handle_id INTEGER, date INTEGER, is_from_me INTEGER)");
      s.execute("INSERT INTO handle VALUES (1, 'GE-LIFE'), (2, 'OCBC'), (3, 'Likely-SCAM')");
    }
  }

  // --- code extraction ---

  @Test
  void extractsSixDigitCodeFromSmsText() {
    assertThat(
            MessagesOtpReader.extractCode(
                "Your One-Time Password is 482913. It expires in 5 minutes. Ref: AB12"))
        .contains("482913");
  }

  @Test
  void ignoresLongerDigitRuns() {
    assertThat(MessagesOtpReader.extractCode("Call 1800123456 or use code 004211"))
        .contains("004211");
    assertThat(MessagesOtpReader.extractCode("Policy 0123456789 updated")).isEmpty();
  }

  @Test
  void noCodeInTextIsEmpty() {
    assertThat(MessagesOtpReader.extractCode("Thanks for your payment")).isEmpty();
    assertThat(MessagesOtpReader.extractCode(null)).isEmpty();
  }

  // --- attributedBody decoding ---

  @Test
  void decodesShortTextFromAttributedBody() {
    assertThat(MessagesOtpReader.decodeAttributedBody(attributedBody("OTP 123456 for login")))
        .isEqualTo("OTP 123456 for login");
  }

  @Test
  void decodesTextLongerThan127BytesFromAttributedBody() {
    String text = "Your code is 654321. " + "x".repeat(300);
    assertThat(MessagesOtpReader.decodeAttributedBody(attributedBody(text))).isEqualTo(text);
  }

  @Test
  void undecodableAttributedBodyIsNull() {
    assertThat(MessagesOtpReader.decodeAttributedBody(new byte[] {1, 2, 3})).isNull();
    assertThat(MessagesOtpReader.decodeAttributedBody(null)).isNull();
  }

  // --- database lookup ---

  @Test
  void findsCodeFromSenderReceivedSinceGivenTime() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(1, "Your OTP is 111111", null, now.minusSeconds(600), false);
    insert(2, "OCBC code 222222", null, now.plusSeconds(5), false);
    insert(1, "Your OTP is 333333", null, now.plusSeconds(10), false);

    MessagesOtpReader reader = new MessagesOtpReader(db);

    assertThat(reader.findCode("GE-LIFE", null, now)).contains("333333");
  }

  @Test
  void usesAttributedBodyWhenTextColumnIsNull() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(1, null, attributedBody("Your OTP is 444444"), now.plusSeconds(3), false);

    assertThat(new MessagesOtpReader(db).findCode("GE-LIFE", null, now)).contains("444444");
  }

  @Test
  void ignoresMessagesSentByMe() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(1, "fwd 555555", null, now.plusSeconds(3), true);

    assertThat(new MessagesOtpReader(db).findCode("GE-LIFE", null, now)).isEmpty();
  }

  @Test
  void doesNotReturnTheSameMessageTwice() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(1, "Your OTP is 666666", null, now.plusSeconds(3), false);
    MessagesOtpReader reader = new MessagesOtpReader(db);

    assertThat(reader.findCode("GE-LIFE", null, now)).contains("666666");
    assertThat(reader.findCode("GE-LIFE", null, now)).isEmpty();
  }

  @Test
  void concurrentRequestsNeverGetTheSameMessage() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(1, "Your OTP is 666666", null, now.plusSeconds(3), false);
    MessagesOtpReader reader = new MessagesOtpReader(db);

    ExecutorService executor = Executors.newFixedThreadPool(8);
    try {
      List<Callable<Optional<String>>> requests =
          Collections.nCopies(8, () -> reader.findCode("GE-LIFE", null, now));
      int found = 0;
      for (Future<Optional<String>> answer : executor.invokeAll(requests)) {
        found += answer.get().isPresent() ? 1 : 0;
      }
      assertThat(found).isEqualTo(1);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void keywordSkipsOtherMessagesFromTheSameSender() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(3, "Your one-time security code is 193478", null, now.plusSeconds(3), false);
    insert(3, "Parcel held, pay 123456 fee at http://x.example", null, now.plusSeconds(9), false);

    assertThat(new MessagesOtpReader(db).findCode("Likely-SCAM", "One-Time Security Code", now))
        .contains("193478");
  }

  @Test
  void keywordWithNoMatchingMessageIsEmpty() throws Exception {
    Instant now = Instant.parse("2026-12-30T01:00:00Z");
    insert(3, "Parcel held, pay 123456 fee", null, now.plusSeconds(3), false);

    assertThat(new MessagesOtpReader(db).findCode("Likely-SCAM", "one-time security code", now))
        .isEmpty();
  }

  @Test
  void existingDatabaseIsReadable() {
    assertThat(new MessagesOtpReader(db).isReadable()).isTrue();
  }

  @Test
  void missingDatabaseIsNotReadable() {
    assertThat(new MessagesOtpReader(tempDir.resolve("nope.db")).isReadable()).isFalse();
  }

  @Test
  void missingDatabaseIsEmpty() {
    assertThat(
            new MessagesOtpReader(tempDir.resolve("nope.db"))
                .findCode("GE-LIFE", null, Instant.now()))
        .isEmpty();
  }

  private void insert(long handleId, String text, byte[] body, Instant date, boolean fromMe)
      throws Exception {
    try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
        PreparedStatement ps =
            c.prepareStatement(
                "INSERT INTO message (ROWID, text, attributedBody, handle_id, date, is_from_me)"
                    + " VALUES (?, ?, ?, ?, ?, ?)")) {
      ps.setLong(1, nextRowId++);
      ps.setString(2, text);
      ps.setBytes(3, body);
      ps.setLong(4, handleId);
      ps.setLong(5, MessagesOtpReader.toAppleNanos(date));
      ps.setInt(6, fromMe ? 1 : 0);
      ps.executeUpdate();
    }
  }

  /** Builds a minimal typedstream blob the way Messages stores the message body. */
  static byte[] attributedBody(String text) {
    byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {0x04, 0x0b});
    out.writeBytes("streamtyped".getBytes(StandardCharsets.US_ASCII));
    out.writeBytes(new byte[] {(byte) 0x81, (byte) 0xe8, 0x03, (byte) 0x84, 0x01, 0x40});
    out.writeBytes(new byte[] {(byte) 0x84, (byte) 0x84, (byte) 0x84, 0x12});
    out.writeBytes("NSAttributedString".getBytes(StandardCharsets.US_ASCII));
    out.writeBytes(new byte[] {0x00, (byte) 0x84, (byte) 0x84, 0x08});
    out.writeBytes("NSObject".getBytes(StandardCharsets.US_ASCII));
    out.writeBytes(new byte[] {0x00, (byte) 0x85, (byte) 0x92, (byte) 0x84, (byte) 0x84});
    out.writeBytes(new byte[] {(byte) 0x84, 0x08});
    out.writeBytes("NSString".getBytes(StandardCharsets.US_ASCII));
    out.writeBytes(new byte[] {0x01, (byte) 0x94, (byte) 0x84, 0x01, 0x2b});
    if (utf8.length < 0x80) {
      out.write(utf8.length);
    } else {
      out.write(0x81);
      out.write(utf8.length & 0xff);
      out.write((utf8.length >> 8) & 0xff);
    }
    out.writeBytes(utf8);
    out.writeBytes(new byte[] {(byte) 0x86, (byte) 0x84, 0x02, 0x69, 0x49});
    return out.toByteArray();
  }
}
