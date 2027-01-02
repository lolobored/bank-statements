package org.lolobored.banktivitysync.service.prices;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Prices that could not be imported into Banktivity (open vault, CLI error), kept in a JSON file
 * and imported on the next run.
 */
public class PendingPrices {

  private static final Logger logger = LoggerFactory.getLogger(PendingPrices.class);

  private final ObjectMapper objectMapper =
      new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
  private final Path file;
  private final Writer writer;

  /** Writes the rows to a file. */
  @FunctionalInterface
  interface Writer {
    void write(Path target, Object rows) throws IOException;
  }

  public PendingPrices(Path file) {
    this.file = file;
    this.writer = (target, rows) -> objectMapper.writeValue(target.toFile(), rows);
  }

  PendingPrices(Path file, Writer writer) {
    this.file = file;
    this.writer = writer;
  }

  public Path file() {
    return file;
  }

  /**
   * The pending prices, without touching the file.
   *
   * @throws BanktivityException when it is unreadable
   */
  public List<PendingPrice> peek() {
    try {
      return read();
    } catch (Exception e) {
      throw new BanktivityException(
          "Pending prices file [" + file + "] is unreadable: " + e.getMessage(), e);
    }
  }

  private List<PendingPrice> read() throws IOException {
    if (!Files.exists(file)) {
      return List.of();
    }
    List<Map<String, String>> rows =
        objectMapper.readValue(file.toFile(), new TypeReference<>() {});
    List<PendingPrice> prices = new ArrayList<>();
    for (Map<String, String> row : rows) {
      prices.add(
          new PendingPrice(
              row.get("symbol"),
              LocalDate.parse(row.get("date")),
              new BigDecimal(row.get("price"))));
    }
    return prices;
  }

  /** The pending prices; an unreadable file is moved aside to {@code <file>.corrupt}. */
  public List<PendingPrice> load() {
    try {
      return read();
    } catch (Exception e) {
      Path aside = file.resolveSibling(file.getFileName() + ".corrupt");
      logger.warn(
          "Pending prices file [{}] is unreadable ({}) — moved to [{}]",
          file,
          e.getMessage(),
          aside);
      try {
        Files.move(file, aside, StandardCopyOption.REPLACE_EXISTING);
      } catch (IOException moveFailure) {
        logger.warn("Could not move [{}] aside: {}", file, moveFailure.getMessage());
      }
      return List.of();
    }
  }

  /**
   * Replaces the pending prices; an empty list deletes the file. A save that fails or is stopped
   * leaves the file as it was.
   */
  public void save(List<PendingPrice> prices) {
    try {
      if (prices.isEmpty()) {
        Files.deleteIfExists(file);
        return;
      }
      List<Map<String, String>> rows = new ArrayList<>();
      for (PendingPrice p : prices) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("symbol", p.symbol());
        row.put("date", p.date().toString());
        row.put("price", p.price().toPlainString());
        rows.add(row);
      }
      replace(rows);
    } catch (IOException e) {
      throw new BanktivityException(
          "could not write pending prices to " + file + ": " + e.getMessage(), e);
    }
  }

  /** Writes next to the file, then moves over it in one step. */
  private void replace(Object rows) throws IOException {
    Path temporary =
        Files.createTempFile(
            file.toAbsolutePath().getParent(), file.getFileName().toString(), ".tmp");
    try {
      writer.write(temporary, rows);
      try {
        Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temporary);
    }
  }
}
