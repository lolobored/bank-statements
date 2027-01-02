package org.lolobored.banktivitysync.service.otp;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Reads SMS one-time passwords from the macOS Messages database ({@code
 * ~/Library/Messages/chat.db}). Needs iPhone "Text Message Forwarding" to this Mac, and Full Disk
 * Access for the app that launches the JVM (e.g. Terminal or iTerm).
 *
 * <p>The database is opened read-only, only messages from the given sender received after a given
 * time are queried, and message text is never logged.
 */
public class MessagesOtpReader {

  private static final Logger logger = LoggerFactory.getLogger(MessagesOtpReader.class);

  public static final Path DEFAULT_DB =
      Path.of(System.getProperty("user.home"), "Library", "Messages", "chat.db");

  /** Messages stores dates as nanoseconds since 2001-01-01T00:00:00Z. */
  private static final long APPLE_EPOCH_SECONDS = 978_307_200L;

  private static final Pattern CODE = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");
  private static final byte[] NSSTRING = "NSString".getBytes(StandardCharsets.US_ASCII);

  private static final String QUERY =
      "SELECT m.ROWID, m.text, m.attributedBody FROM message m"
          + " JOIN handle h ON h.ROWID = m.handle_id"
          + " WHERE h.id = ? AND m.is_from_me = 0 AND m.date > ?"
          + " ORDER BY m.date DESC";

  private final Path dbPath;
  // Messages already used for a code in this run, so a code is never submitted twice
  private final Set<Long> consumed = new HashSet<>();

  public MessagesOtpReader(Path dbPath) {
    this.dbPath = dbPath;
  }

  /**
   * Whether the Messages database can be queried. Actually runs a query: without Full Disk Access,
   * macOS privacy protection blocks the read even when the file permissions allow it.
   */
  public boolean isReadable() {
    if (!Files.exists(dbPath)) {
      return false;
    }
    try (Connection c = DriverManager.getConnection(jdbcUrl());
        PreparedStatement ps = c.prepareStatement("SELECT 1 FROM message LIMIT 1");
        ResultSet ignored = ps.executeQuery()) {
      return true;
    } catch (SQLException e) {
      return false;
    }
  }

  private String jdbcUrl() {
    return "jdbc:sqlite:file:" + dbPath + "?mode=ro";
  }

  /**
   * Returns the code in the newest unused message from {@code sender} received after {@code since},
   * and marks that message as used.
   *
   * @param keyword if not null, only messages containing it (case-insensitive) are considered —
   *     needed when other messages share the sender, e.g. Singapore's {@code Likely-SCAM} label for
   *     all unregistered overseas senders
   */
  public synchronized Optional<String> findCode(String sender, String keyword, Instant since) {
    if (!Files.isReadable(dbPath)) {
      logger.warn(
          "Messages database [{}] is not readable — grant Full Disk Access to your terminal",
          dbPath);
      return Optional.empty();
    }
    try (Connection c = DriverManager.getConnection(jdbcUrl());
        PreparedStatement ps = c.prepareStatement(QUERY)) {
      ps.setString(1, sender);
      ps.setLong(2, toAppleNanos(since));
      try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
          long rowId = rs.getLong(1);
          if (consumed.contains(rowId)) {
            continue;
          }
          String text = rs.getString(2);
          if (text == null || text.isBlank()) {
            text = decodeAttributedBody(rs.getBytes(3));
          }
          if (keyword != null
              && !keyword.isBlank()
              && (text == null || !text.toLowerCase().contains(keyword.toLowerCase()))) {
            continue;
          }
          Optional<String> code = extractCode(text);
          if (code.isPresent()) {
            consumed.add(rowId);
            return code;
          }
        }
      }
    } catch (SQLException e) {
      logger.warn("Could not query Messages database: {}", e.getMessage());
    }
    return Optional.empty();
  }

  /** First standalone 6-digit number in the text. */
  static Optional<String> extractCode(String text) {
    if (text == null) {
      return Optional.empty();
    }
    Matcher m = CODE.matcher(text);
    return m.find() ? Optional.of(m.group()) : Optional.empty();
  }

  /**
   * Extracts the message text from an {@code attributedBody} blob (an NSArchiver typedstream of an
   * NSAttributedString). Recent macOS versions often leave the {@code text} column empty and keep
   * the body only here. The string follows the {@code NSString} class name, a few type bytes and a
   * {@code '+'} marker, prefixed by its length: one byte, or 0x81 then a 2-byte little-endian
   * length, or 0x82 then a 4-byte little-endian length.
   *
   * @return the text, or null if the blob cannot be decoded
   */
  static String decodeAttributedBody(byte[] blob) {
    if (blob == null) {
      return null;
    }
    int start = indexOf(blob, NSSTRING);
    if (start < 0) {
      return null;
    }
    int i = start + NSSTRING.length;
    int limit = Math.min(blob.length, i + 12);
    while (i < limit && blob[i] != '+') {
      i++;
    }
    if (i >= limit) {
      return null;
    }
    i++;
    if (i >= blob.length) {
      return null;
    }
    int lengthByte = blob[i++] & 0xff;
    int length;
    if (lengthByte == 0x81) {
      if (i + 2 > blob.length) return null;
      length = (blob[i] & 0xff) | (blob[i + 1] & 0xff) << 8;
      i += 2;
    } else if (lengthByte == 0x82) {
      if (i + 4 > blob.length) return null;
      length =
          (blob[i] & 0xff)
              | (blob[i + 1] & 0xff) << 8
              | (blob[i + 2] & 0xff) << 16
              | (blob[i + 3] & 0xff) << 24;
      i += 4;
    } else {
      length = lengthByte;
    }
    if (length < 0 || i + length > blob.length) {
      return null;
    }
    return new String(blob, i, length, StandardCharsets.UTF_8);
  }

  static long toAppleNanos(Instant instant) {
    return (instant.getEpochSecond() - APPLE_EPOCH_SECONDS) * 1_000_000_000L + instant.getNano();
  }

  private static int indexOf(byte[] haystack, byte[] needle) {
    outer:
    for (int i = 0; i <= haystack.length - needle.length; i++) {
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          continue outer;
        }
      }
      return i;
    }
    return -1;
  }
}
