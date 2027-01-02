package org.lolobored.banktivitysync.service.prices;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;

class PendingPricesTest {

  @TempDir Path dir;

  @Test
  void missingFileIsEmpty() {
    assertThat(new PendingPrices(dir.resolve("pending-prices.json")).load()).isEmpty();
  }

  @Test
  void roundTripsPrices() {
    PendingPrices pending = new PendingPrices(dir.resolve("pending-prices.json"));
    List<PendingPrice> prices =
        List.of(
            new PendingPrice("rdfl", LocalDate.of(2026, 12, 29), new BigDecimal("0.933")),
            new PendingPrice("d05.si", LocalDate.of(2026, 12, 30), new BigDecimal("62.17")));

    pending.save(prices);

    assertThat(pending.load()).isEqualTo(prices);
  }

  @Test
  void savingEmptyDeletesFile() {
    Path file = dir.resolve("pending-prices.json");
    PendingPrices pending = new PendingPrices(file);
    pending.save(List.of(new PendingPrice("rdfl", LocalDate.of(2026, 12, 29), BigDecimal.ONE)));

    pending.save(List.of());

    assertThat(file).doesNotExist();
  }

  @Test
  void corruptFileIsMovedAsideAndEmpty() throws Exception {
    Path file = dir.resolve("pending-prices.json");
    Files.writeString(file, "{not json");

    assertThat(new PendingPrices(file).load()).isEmpty();
    assertThat(file).doesNotExist();
    assertThat(dir.resolve("pending-prices.json.corrupt")).hasContent("{not json");
  }

  @Test
  void aSaveThatFailsLeavesTheFileAsItWas() throws Exception {
    Path file = dir.resolve("pending-prices.json");
    List<PendingPrice> saved =
        List.of(new PendingPrice("rdfl", LocalDate.of(2026, 12, 29), BigDecimal.ONE));
    new PendingPrices(file).save(saved);
    String before = Files.readString(file);
    // stops in the middle of writing
    PendingPrices failing =
        new PendingPrices(
            file,
            (target, rows) -> {
              Files.writeString(target, "[{");
              throw new IOException("disk full");
            });

    assertThatThrownBy(() ->
            failing.save(
                List.of(new PendingPrice("d05.si", LocalDate.of(2026, 12, 30), BigDecimal.TEN))))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("disk full");

    assertThat(file).hasContent(before);
    assertThat(dir).isDirectoryContaining(path -> path.equals(file));
    assertThat(dir.toFile().list()).containsExactly("pending-prices.json");
  }

  @Test
  void savingReplacesTheFileAndLeavesNothingElse() {
    PendingPrices pending = new PendingPrices(dir.resolve("pending-prices.json"));
    pending.save(
        List.of(new PendingPrice("rdfl", LocalDate.of(2026, 12, 29), new BigDecimal("1.5"))));
    List<PendingPrice> newer =
        List.of(new PendingPrice("rdfl", LocalDate.of(2026, 12, 30), new BigDecimal("2.5")));

    pending.save(newer);

    assertThat(pending.load()).isEqualTo(newer);
    assertThat(dir.toFile().list()).containsExactly("pending-prices.json");
  }
}
