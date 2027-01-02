package org.lolobored.banktivitysync.utils;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileUtilityTest {

  @Test
  void readsAFileInItsOwnEncoding(@TempDir Path downloads) throws Exception {
    Path file = downloads.resolve("00000000001.csv");
    Files.write(file, "Débit;Crédit;INTÉRÊTS".getBytes(StandardCharsets.ISO_8859_1));

    String content =
        FileUtility.readDownloadedFile(downloads.toFile(), 5, StandardCharsets.ISO_8859_1);

    assertThat(content).isEqualTo("Débit;Crédit;INTÉRÊTS");
    assertThat(file).doesNotExist();
  }
}
