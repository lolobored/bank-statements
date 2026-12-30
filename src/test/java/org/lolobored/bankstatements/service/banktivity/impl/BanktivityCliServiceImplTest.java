package org.lolobored.bankstatements.service.banktivity.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lolobored.bankstatements.model.BanktivityEntry;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;

class BanktivityCliServiceImplTest {

  private static final String TRANSACTIONS =
      """
      [{"date":"2026-12-28","id":1,"title":"transfer","lineItems":[
         {"accountAmount":-500,"accountName":"ocbc-savings","id":88617},
         {"accountAmount":500,"accountName":"uob-checking","id":88618}]},
       {"date":"2026-12-26","id":2,"title":"7 eleven","lineItems":[
         {"accountAmount":-18.56,"accountName":"ocbc-savings","id":88700},
         {"accountAmount":18.56,"accountName":"Groceries","id":88701}]}]
      """;

  private static final String SOURCE_88617 =
      """
      [{"amount":-500,"date":"2026-12-28","details":"OTHR-Other 4223 to Me-","sourceType":"ofx"}]
      """;

  private final List<List<String>> calls = new ArrayList<>();

  private BanktivityCliServiceImpl service(String sourceJson) {
    return new BanktivityCliServiceImpl(command -> {
      calls.add(command);
      return command.contains("transactions") ? TRANSACTIONS : sourceJson;
    });
  }

  @Test
  void keepsOnlyLinesOfTheRequestedAccount() {
    List<BanktivityEntry> entries =
        service(SOURCE_88617)
            .findEntries(
                "ocbc-savings",
                LocalDate.of(2026, 12, 20),
                LocalDate.of(2026, 12, 31),
                Set.of(new BigDecimal("-500.00")));

    assertThat(entries)
        .containsExactly(
            new BanktivityEntry(
                LocalDate.of(2026, 12, 28),
                new BigDecimal("-500.00"),
                "transfer",
                "OTHR-Other 4223 to Me-"),
            new BanktivityEntry(
                LocalDate.of(2026, 12, 26), new BigDecimal("-18.56"), "7 eleven", null));
  }

  @Test
  void fetchesRawDetailsOnlyForAmountsOfInterest() {
    service(SOURCE_88617)
        .findEntries(
            "ocbc-savings",
            LocalDate.of(2026, 12, 20),
            LocalDate.of(2026, 12, 31),
            Set.of(new BigDecimal("-500")));

    assertThat(calls).hasSize(2);
    assertThat(calls.get(1))
        .containsExactly("banktivity-cli", "line-items", "source", "88617", "--format", "compact");
  }

  @Test
  void passesAccountDatesAndVault() {
    BanktivityCliServiceImpl service = service("[]");
    service.configure("/opt/banktivity-cli", "/vaults/My.bank8");

    service.findEntries(
        "ocbc-savings", LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 31), Set.of());

    assertThat(calls.get(0))
        .containsExactly(
            "/opt/banktivity-cli",
            "transactions",
            "list",
            "--account-name",
            "ocbc-savings",
            "--start-date",
            "2026-12-20",
            "--end-date",
            "2026-12-31",
            "--vault",
            "/vaults/My.bank8",
            "--format",
            "compact");
  }

  @Test
  void manualEntryWithoutSourceHasNoRawDetails() {
    List<BanktivityEntry> entries =
        service("[]")
            .findEntries(
                "ocbc-savings",
                LocalDate.of(2026, 12, 20),
                LocalDate.of(2026, 12, 31),
                Set.of(new BigDecimal("-500.00")));

    assertThat(entries.get(0).rawDetails()).isNull();
    assertThat(entries.get(0).matchLabel()).isEqualTo("transfer");
  }

  @Test
  void listsAccountNames() {
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(command ->
            "[{\"id\":93,\"name\":\"ocbc-savings\"},{\"id\":56,\"name\":\"ocbc-card\"}]");

    assertThat(service.accountNames()).containsExactly("ocbc-card", "ocbc-savings");
  }

  @Test
  void lineMemoIsUsedAsBankDescriptionWithoutCallingSource() {
    String created =
        """
        [{"date":"2026-12-30","id":3,"title":"7 eleven",
          "lineItems":[{"accountAmount":-19.4,"accountName":"ocbc-card","id":89092,
                        "memo":"-1234 7-ELEVEN-HARBOURF SGP"},
                       {"accountAmount":19.4,"accountName":"Groceries","id":89093}]}]
        """;
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(command -> {
          calls.add(command);
          return created;
        });

    List<BanktivityEntry> entries =
        service.findEntries(
            "ocbc-card",
            LocalDate.of(2026, 12, 25),
            LocalDate.of(2026, 12, 31),
            Set.of(new BigDecimal("-19.40")));

    assertThat(entries.get(0).rawDetails()).isEqualTo("-1234 7-ELEVEN-HARBOURF SGP");
    assertThat(calls).hasSize(1);
  }

  @Test
  void transactionNoteIsNeverTakenForTheBankDescription() {
    String imported =
        """
        [{"date":"2026-09-12","id":4,"title":"amazon","note":"vinyls",
          "lineItems":[{"accountAmount":-32.76,"accountName":"ocbc-card","id":88000},
                       {"accountAmount":32.76,"accountName":"Music","id":88001}]}]
        """;
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(command ->
            command.contains("transactions")
                ? imported
                : "[{\"details\":\"AMAZON MKTPLC SG SINGAPORE SGP\"}]");

    assertThat(
            service
                .findEntries(
                    "ocbc-card",
                    LocalDate.of(2026, 9, 1),
                    LocalDate.of(2026, 9, 30),
                    Set.of(new BigDecimal("-32.76")))
                .get(0)
                .rawDetails())
        .isEqualTo("AMAZON MKTPLC SG SINGAPORE SGP");
    assertThat(service.lines("ocbc-card", LocalDate.of(2026, 9, 1)).get(0).rawDetails())
        .isEqualTo("AMAZON MKTPLC SG SINGAPORE SGP");
  }

  @Test
  void cliFailureBecomesBanktivityException() {
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(command -> {
          throw new IOException("exit code 66: Account not found: nope");
        });

    assertThatThrownBy(
            () -> service.findEntries("nope", LocalDate.now(), LocalDate.now(), Set.of()))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("Account not found");
  }

  @Test
  void readsScheduledTransactionsWithAmountsRoundedToCents() {
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(command ->
            """
            [{"accountId":"A-UUID","amount":-12.339999999999998,"id":70,
              "recurringTransactionId":11,"startDate":"2020-01-01","templateId":160,
              "templateTitle":"software"}]
            """);

    assertThat(service.scheduledTransactions())
        .containsExactly(
            new org.lolobored.bankstatements.model.banktivity.ScheduledTransaction(
                70, 11, new BigDecimal("-12.34"), 160, "software"));
  }
}
