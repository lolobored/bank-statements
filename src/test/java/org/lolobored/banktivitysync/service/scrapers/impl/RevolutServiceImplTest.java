package org.lolobored.banktivitysync.service.scrapers.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.conversion.impl.RevolutCSVConversionServiceImpl;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.springframework.test.util.ReflectionTestUtils;

class RevolutServiceImplTest {

  private static final String HEADER =
      "Date;Reference;Paid Out (GBP);Paid In (GBP);Exchange Out;Exchange In;Balance;Category\n";
  private static final String COFFEE = "01 March 2024;COFFEE;3.50;;;;100;Food\n";
  private static final String LUNCH = "02 March 2024;LUNCH;12;;;;88;Food\n";

  @TempDir Path statements;
  @TempDir Path downloads;

  private SiteResult read() throws Exception {
    RevolutServiceImpl service = new RevolutServiceImpl();
    ReflectionTestUtils.setField(
        service, "revolutCSVConversionService", new RevolutCSVConversionServiceImpl());
    Site site = new Site();
    site.setName("revolut");
    site.setStatementsDirectory(statements.toString());
    site.setWaitTime(1);
    return service.download(null, site, downloads, new Wanted(true, false));
  }

  private Path file(String name, String content) throws Exception {
    return Files.writeString(statements.resolve(name), content);
  }

  @Test
  void eachFileIsReadAndLeftWhereItIs() throws Exception {
    Path pounds = file("Revolut-GBP-Statement-Mar 2024.csv", HEADER + COFFEE);
    Path euros = file("Revolut-EUR-Statement-Mar 2024.csv", HEADER + LUNCH);
    file("other.csv", "not read");

    SiteResult result = read();

    assertThat(result.statements())
        .extracting(Statement::getAccountNumber, Statement::getSource)
        .containsExactlyInAnyOrder(tuple("revolut-gbp", pounds), tuple("revolut-eur", euros));
    assertThat(result.problems()).isEmpty();
    assertThat(pounds).hasContent(HEADER + COFFEE);
    assertThat(euros).exists();
  }

  @Test
  void aFileThatCannotBeParsedIsAProblemAndTheOthersGoOn() throws Exception {
    Path broken =
        file("Revolut-EUR-Statement-Mar 2024.csv", HEADER + "hunter2;COFFEE;3.50;;;;100;Food\n");
    Path good = file("Revolut-GBP-Statement-Mar 2024.csv", HEADER + COFFEE);

    SiteResult result = read();

    assertThat(result.statements()).extracting(Statement::getSource).containsExactly(good);
    assertThat(result.problems())
        .singleElement()
        .asString()
        .contains("[Revolut-EUR-Statement-Mar 2024.csv]")
        .doesNotContain("hunter2");
    assertThat(broken).exists();
  }

  @Test
  void aFileThatIsNoStatementIsNotTakenForAnEmptyOne() throws Exception {
    file("Revolut-EUR-Statement-Mar 2024.csv", "");
    Path nothingNew = file("Revolut-GBP-Statement-Mar 2024.csv", HEADER);

    SiteResult result = read();

    assertThat(result.statements()).extracting(Statement::getSource).containsExactly(nothingNew);
    assertThat(result.problems()).singleElement().asString().contains("Revolut-EUR");
  }

  @Test
  void onlyUnreadableFilesIsAFailureOfTheSite() throws Exception {
    file("Revolut-EUR-Statement-Mar 2024.csv", "");

    assertThatThrownBy(this::read).hasMessageContaining("[Revolut-EUR-Statement-Mar 2024.csv]");
  }

  @Test
  void whatTwoFilesOfAnAccountShareIsTakenOnce() throws Exception {
    // the second coffee is a real one: a file never repeats a transaction
    file("Revolut-GBP-Statement-Mar 2024 (1).csv", HEADER + COFFEE + COFFEE + LUNCH);
    file("Revolut-GBP-Statement-Mar 2024.csv", HEADER + COFFEE);

    List<Statement> read = read().statements();

    assertThat(read).hasSize(2);
    assertThat(read.stream().flatMap(s -> s.getTransactions().stream()))
        .extracting(Transaction::getLabel, Transaction::getAmount)
        .containsExactlyInAnyOrder(
            tuple("COFFEE", new BigDecimal("-3.50")),
            tuple("COFFEE", new BigDecimal("-3.50")),
            tuple("LUNCH", new BigDecimal("-12")));
  }
}
