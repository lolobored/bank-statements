package org.lolobored.banktivitysync.service.banktivity.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.banktivity.Security;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class BanktivityCliServiceImplTest {

  private static final String TRANSACTIONS =
      """
      [{"date":"2026-12-28","id":1,"title":"transfer","lineItems":[
         {"accountAmount":-500,"accountName":"ocbc-savings","id":88617},
         {"accountAmount":500,"accountName":"uob-checking","id":88618}]},
       {"date":"2026-12-26","id":2,"title":"7 eleven","lineItems":[
         {"accountAmount":-18.56,"accountName":"ocbc-savings","cleared":true,"id":88700},
         {"accountAmount":18.56,"accountName":"Groceries","id":88701}]}]
      """;

  private static final String DETAILS =
      """
      [{"line":88617,"details":"OTHR-Other 4223 to Me-"},{"line":88700,"details":"7-ELEVEN SGP"}]
      """;

  private final List<List<String>> calls = new ArrayList<>();

  @TempDir private Path library;

  /** Never looks at the environment or the real vault of whoever runs the tests. */
  private BanktivityCliServiceImpl configured(BanktivityCliServiceImpl.CommandRunner runner) {
    BanktivityCliServiceImpl service = new BanktivityCliServiceImpl(runner, null, library);
    service.configure("cli", "/tmp/Test.bank8");
    return service;
  }

  private BanktivityCliServiceImpl withoutVaultOption(String environmentVault) {
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(
            command -> {
              calls.add(command);
              return command.contains("get") ? "{\"id\":7,\"date\":\"2026-12-20\"}" : "[]";
            },
            environmentVault,
            library);
    service.configure("cli", null);
    return service;
  }

  @Test
  void readsNameTheOnlyVaultWhenNoneIsSet() throws IOException {
    // the CLI doesn't look for the vault itself
    Path vault = Files.createDirectories(library.resolve("SOME-ID/1.bank8"));
    BanktivityCliServiceImpl service = withoutVaultOption(null);

    service.accountNames();
    service.find(7);

    assertThat(calls).hasSize(2);
    assertThat(calls).allSatisfy(c -> assertThat(c).containsSequence("--vault", vault.toString()));
  }

  @Test
  void theEnvironmentsVaultComesBeforeTheLibrary() throws IOException {
    Files.createDirectories(library.resolve("SOME-ID/1.bank8"));

    withoutVaultOption("/vaults/Env.bank8").accountNames();

    assertThat(calls.get(0)).containsSequence("--vault", "/vaults/Env.bank8");
  }

  @Test
  void theOptionsVaultComesBeforeTheEnvironments() {
    BanktivityCliServiceImpl service = withoutVaultOption("/vaults/Env.bank8");
    service.configure("cli", "/vaults/Option.bank8");

    service.accountNames();

    assertThat(calls.get(0)).containsSequence("--vault", "/vaults/Option.bank8");
  }

  @Test
  void aBlankVaultSettingCountsAsUnset() throws IOException {
    Path vault = Files.createDirectories(library.resolve("SOME-ID/1.bank8"));
    BanktivityCliServiceImpl service = withoutVaultOption(" ");
    service.configure("cli", " ");

    service.accountNames();

    assertThat(calls.get(0)).containsSequence("--vault", vault.toString());
  }

  @Test
  void noVaultInTheLibraryIsAnError() {
    BanktivityCliServiceImpl service = withoutVaultOption(null);

    assertThatThrownBy(service::accountNames)
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("0 vaults")
        .hasMessageContaining("--banktivity-vault");
    assertThat(calls).isEmpty();
  }

  @Test
  void severalVaultsAreNotGuessedBetween() throws IOException {
    Files.createDirectories(library.resolve("SOME-ID/1.bank8"));
    Files.createDirectories(library.resolve("OTHER-ID/1.bank8"));
    BanktivityCliServiceImpl service = withoutVaultOption(null);

    assertThatThrownBy(service::accountNames)
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("--banktivity-vault");
    assertThat(calls).isEmpty();
  }

  private BanktivityCliServiceImpl service(String details) {
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          return command.contains("transactions") ? TRANSACTIONS : details;
        });
    service.configure("cli", "/tmp/Test.bank8");
    return service;
  }

  @Test
  void keepsOnlyLinesOfTheRequestedAccount() {
    List<BanktivityEntry> entries =
        service(DETAILS)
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
                "OTHR-Other 4223 to Me-",
                88617,
                false),
            new BanktivityEntry(
                LocalDate.of(2026, 12, 26),
                new BigDecimal("-18.56"),
                "7 eleven",
                null,
                88700,
                true));
  }

  @Test
  void readsNoDescriptionWhenNoAmountIsOfInterest() {
    service(DETAILS)
        .findEntries(
            "ocbc-savings",
            LocalDate.of(2026, 12, 20),
            LocalDate.of(2026, 12, 31),
            Set.of(new BigDecimal("-7")));

    assertThat(calls).hasSize(1);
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
        configured(command ->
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
        configured(command -> {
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
        configured(command -> {
          return command.contains("transactions")
              ? imported
              : "[{\"line\":88000,\"details\":\"AMAZON MKTPLC SG SINGAPORE SGP\"}]";
        });

    service.configure("cli", "/tmp/Test.bank8");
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
        configured(command -> {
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
        configured(command ->
            """
            [{"accountId":"A-UUID","amount":-12.339999999999998,"id":70,
              "recurringTransactionId":11,"startDate":"2020-01-01","templateId":160,
              "templateTitle":"software"}]
            """);

    assertThat(service.scheduledTransactions())
        .containsExactly(
            new org.lolobored.banktivitysync.model.banktivity.ScheduledTransaction(
                70, 11, new BigDecimal("-12.34"), 160, "software"));
  }

  private BanktivityCliServiceImpl recording(String output) {
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          return output;
        });
    service.configure("cli", "/tmp/Test.bank8");
    return service;
  }

  private static NewTransaction shop() {
    return new NewTransaction(
        LocalDate.of(2026, 12, 20),
        "-shop",
        38L,
        List.of(new NewTransaction.Line("card", new BigDecimal("-12.30"), "A \"B\"\nC")));
  }

  /** Runs an import, and returns what was in the file given to the CLI. */
  private JsonNode imported(List<NewTransaction> transactions, String answer, List<Long> ids)
      throws IOException {
    List<String> content = new ArrayList<>();
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          content.add(Files.readString(fileOf(command)));
          return answer;
        });
    service.configure("cli", "/tmp/Test.bank8");
    ids.addAll(service.importAll(transactions));
    return new ObjectMapper().readTree(content.get(0));
  }

  private static Path fileOf(List<String> command) {
    return Path.of(command.get(3).substring("--file=".length()));
  }

  @Test
  void importsInvestments() throws IOException {
    LocalDate day = LocalDate.of(2027, 1, 15);
    var sale =
        new NewTransaction.Security(
            "EXMPL", new BigDecimal("100"), new BigDecimal("10.5"), new BigDecimal("5"));
    var income = new NewTransaction.Security("EXMPL", null, null, null);
    JsonNode file =
        imported(
            List.of(
                new NewTransaction(
                    day,
                    "Sell EXMPL",
                    null,
                    List.of(
                        new NewTransaction.Line(
                            "funds", new BigDecimal("1045"), "REF2 SELL", sale))),
                new NewTransaction(
                    day,
                    "Dividend EXMPL",
                    null,
                    List.of(
                        new NewTransaction.Line(
                            "funds", new BigDecimal("7"), "REF1 Dividends", income))),
                new NewTransaction(
                    day,
                    "Loan Drawdown",
                    null,
                    List.of(
                        new NewTransaction.Line(
                            "funds", new BigDecimal("400"), "REF5 Loan Drawdown"),
                        new NewTransaction.Line("loan", new BigDecimal("-400"), null)))),
            "[{\"id\":7},{\"id\":8},{\"id\":9}]",
            new ArrayList<>());

    assertThat(file)
        .isEqualTo(
            new ObjectMapper()
                .readTree(
                    """
                    [{"date":"2027-01-15","title":"Sell EXMPL","transaction_type":"sell",
                      "line_items":[{"account_name":"funds","amount":1045,"cleared":true,
                        "details":"REF2 SELL","match":"new",
                        "security":{"symbol":"EXMPL","shares":100,"price_per_share":10.5,"fee":5}}]},
                     {"date":"2027-01-15","title":"Dividend EXMPL","transaction_type":"dividend",
                      "line_items":[{"account_name":"funds","amount":7,"cleared":true,
                        "details":"REF1 Dividends","match":"new","security":{"symbol":"EXMPL"}}]},
                     {"date":"2027-01-15","title":"Loan Drawdown","transaction_type":"transfer",
                      "line_items":[{"account_name":"funds","amount":400,"cleared":true,
                        "details":"REF5 Loan Drawdown","match":"new"},
                       {"account_name":"loan","amount":-400,"cleared":false}]}]
                    """));
  }

  @Test
  void aTradeListedWithoutItsCashGetsItFromTheTrades() {
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          if (command.get(0).endsWith("sqlite3")) return "[]";
          if (command.contains("trades")) {
            return "[{\"id\":3,\"accountName\":\"funds\",\"amount\":1045.0}]";
          }
          String transaction =
              """
              {"date":"2027-01-15","id":3,"title":"Sell",
               "lineItems":[{"accountAmount":0,"accountName":"funds","id":5},
                            {"accountAmount":0,"accountName":"","id":6}]}
              """;
          return command.contains("get") ? transaction : "[" + transaction + "]";
        });
    service.configure("cli", "/tmp/Test.bank8");
    LocalDate day = LocalDate.of(2027, 1, 15);

    assertThat(service.findEntries("funds", day, day, Set.of()))
        .singleElement()
        .satisfies(e -> assertThat(e.amount()).isEqualByComparingTo("1045"));
    assertThat(service.lines("funds", day).get(0).amount()).isEqualByComparingTo("1045");
    assertThat(service.find(3).orElseThrow().lines().get(0).amount()).isEqualByComparingTo("1045");
    // read once for all of them
    assertThat(calls.stream().filter(c -> c.contains("trades"))).hasSize(1);
  }

  @Test
  void positionOnlyHasTheAccountsOwnUnits() {
    BanktivityCliServiceImpl service =
        configured(command ->
            command.contains("balance")
                ? "{\"balance\":12.3}"
                : """
                [{"accountName":"funds","symbol":"EXMPL","shares":100.5},
                 {"accountName":"other","symbol":"EXMPL","shares":7}]
                """);
    service.configure("cli", "/tmp/Test.bank8");

    var position = service.position("funds");

    assertThat(position.cash()).isEqualByComparingTo("12.30");
    assertThat(position.unitsBySymbol()).containsOnlyKeys("EXMPL");
    assertThat(position.unitsBySymbol().get("EXMPL")).isEqualByComparingTo("100.5");
  }

  @Test
  void importsWithTheBankTextClearedAndNew() throws IOException {
    List<Long> ids = new ArrayList<>();

    JsonNode file = imported(List.of(shop()), "[{\"id\":7}]", ids);

    assertThat(ids).containsExactly(7L);
    assertThat(file)
        .isEqualTo(
            new ObjectMapper()
                .readTree(
                    """
                    [{"date":"2026-12-20","title":"-shop","transaction_type":"withdrawal",
                      "line_items":[
                        {"account_name":"card","amount":-12.30,"cleared":true,
                         "details":"A \\"B\\"\\nC","match":"new"},
                        {"account_id":38,"amount":12.30}]}]
                    """));
    assertThat(calls.get(0)).startsWith("cli", "transactions", "import");
    assertThat(calls.get(0)).endsWith("--vault", "/tmp/Test.bank8", "--format", "compact");
    // it holds bank data
    assertThat(fileOf(calls.get(0))).doesNotExist();
  }

  @Test
  void secondSideOfATransferIsMatched() throws IOException {
    NewTransaction transfer =
        new NewTransaction(
            LocalDate.of(2026, 12, 20),
            "transfer",
            null,
            List.of(
                new NewTransaction.Line("a", new BigDecimal("-5"), "OUT"),
                new NewTransaction.Line("b", new BigDecimal("5"), "IN")));

    JsonNode file = imported(List.of(transfer), "[{\"id\":7}]", new ArrayList<>()).get(0);

    assertThat(file.path("transaction_type").asText()).isEqualTo("transfer");
    assertThat(file.path("line_items")).hasSize(2);
    assertThat(file.path("line_items").findValuesAsText("match")).containsExactly("new", "matched");
  }

  @Test
  void anIdMissingFromTheAnswerIsAFailure() {
    assertThatThrownBy(() -> imported(List.of(shop()), "[]", new ArrayList<>()))
        .isInstanceOf(BanktivityException.class);
  }

  @Test
  void importsADividendPaidIntoAnotherAccount() throws IOException {
    var fund = new NewTransaction.Security("glsif", null, null, null, new BigDecimal("50.25"));
    NewTransaction dividend =
        new NewTransaction(
            LocalDate.of(2026, 12, 31),
            "Dividend glsif",
            38L,
            List.of(
                new NewTransaction.Line(
                    "ocbc savings", new BigDecimal("50.25"), "GIRO 0123456789 GREAT EASTERN LIFE"),
                new NewTransaction.Line("life insurance", BigDecimal.ZERO, null, fund)));

    JsonNode file = imported(List.of(dividend), "[{\"id\":7}]", new ArrayList<>());

    assertThat(file)
        .isEqualTo(
            new ObjectMapper()
                .readTree(
                    """
                    [{"date":"2026-12-31","title":"Dividend glsif","transaction_type":"dividend",
                      "line_items":[{"account_name":"ocbc savings","amount":50.25,"cleared":true,
                        "details":"GIRO 0123456789 GREAT EASTERN LIFE","match":"new"},
                       {"account_name":"life insurance","amount":0,"cleared":true,
                        "security":{"symbol":"glsif","income":50.25}},
                       {"account_id":38,"amount":-50.25}]}]
                    """));
  }

  @Test
  void knowsWhetherTheCliCanImportIncome() {
    String help = "USAGE: transactions import --file <file>";
    assertThat(recording(help + " {\"symbol\": \"ABC\", \"income\": 50.25}").canImportIncome())
        .isTrue();
    assertThat(recording(help + " Income only has a symbol").canImportIncome()).isFalse();
    BanktivityCliServiceImpl missing =
        configured(command -> {
          throw new IOException("no such file");
        });
    assertThat(missing.canImportIncome()).isFalse();
  }

  @Test
  void knowsWhetherTheCliCanImport() {
    assertThat(recording("USAGE: transactions import --file <file>").canImport()).isTrue();
    // an older version shows the help of the group instead
    assertThat(recording("SUBCOMMANDS: list, create").canImport()).isFalse();
  }

  @Test
  void findsAStoredTransaction() {
    var found =
        recording(
                "{\"id\":7,\"date\":\"2026-12-20\",\"title\":\"shop\",\"lineItems\":[{\"accountName\":\"card\","
                    + "\"accountAmount\":-12.3,\"memo\":\"A\"}]}")
            .find(7);

    assertThat(found).isPresent();
    assertThat(found.get().lines())
        .containsExactly(new NewTransaction.Line("card", new BigDecimal("-12.30"), "A"));
  }

  @Test
  void deletedTransactionIsNotFound() {
    BanktivityCliServiceImpl service =
        configured(command -> {
          throw new IOException("exit code 66: Error: [not_found] Transaction not found: 7");
        });

    assertThat(service.find(7)).isEmpty();
  }

  @Test
  void onlyImportingAndDeletingMayWrite() {
    for (String[] write : new String[][] {{"transactions", "import"}, {"transactions", "delete"}}) {
      assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", write[0], write[1]))).isTrue();
    }
    assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "transactions", "list"))).isFalse();
    assertThat(
            BanktivityCliServiceImpl.isWrite(
                List.of("cli", "accounts", "list", "transactions", "import")))
        .isFalse();
  }

  @Test
  void parsesSecuritiesList() {
    BanktivityCliServiceImpl service =
        recording(
            "[{\"currency\":\"GBP\",\"id\":57,\"name\":\"Example Growth\",\"securityType\":1,"
                + "\"symbol\":\"exgr\",\"uniqueId\":\"X\"},"
                + "{\"currency\":\"SGD\",\"id\":44,\"name\":\"sample\",\"symbol\":\"smpl.si\"}]");

    assertThat(service.securities())
        .containsExactly(
            new Security("exgr", "Example Growth", "GBP"),
            new Security("smpl.si", "sample", "SGD"));
    assertThat(calls.get(0))
        .containsExactly(
            "cli", "securities", "list", "--vault", "/tmp/Test.bank8", "--format", "compact");
  }

  @Test
  void importWritesDateCloseCsvAndParsesCounts() throws IOException {
    List<String> csv = new ArrayList<>();
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          csv.add(Files.readString(priceFileOf(command)));
          return "{\"securitySymbol\":\"exgr\",\"imported\":1,\"updated\":2,\"skipped\":3,"
              + "\"totalPrices\":9}";
        });
    Map<LocalDate, BigDecimal> prices = new LinkedHashMap<>();
    prices.put(LocalDate.of(2026, 12, 29), new BigDecimal("1.5E+1"));
    prices.put(LocalDate.of(2026, 12, 28), new BigDecimal("0.933000"));

    ImportResult result = service.importPrices("exgr", prices);

    assertThat(result).isEqualTo(new ImportResult(1, 2, 3));
    assertThat(csv).containsExactly("date,close\n2026-12-28,0.933\n2026-12-29,15\n");
    List<String> command = calls.get(0);
    assertThat(command)
        .containsExactly(
            "cli",
            "securities",
            "import-prices",
            "--symbol",
            "exgr",
            "--file",
            priceFileOf(command).toString(),
            "--update-existing",
            "--vault",
            "/tmp/Test.bank8",
            "--format",
            "compact");
    assertThat(priceFileOf(command)).doesNotExist();
  }

  private static Path priceFileOf(List<String> command) {
    return Path.of(command.get(command.indexOf("--file") + 1));
  }

  @Test
  void readsTheLatestPriceUpToADate() {
    BanktivityCliServiceImpl service =
        recording("[{\"closePrice\":61.629999999999995,\"date\":\"2026-12-28\",\"id\":1}]");

    assertThat(service.latestPrice("smpl.si", LocalDate.of(2026, 12, 30)))
        .contains(
            new StoredPrice(LocalDate.of(2026, 12, 28), new BigDecimal("61.629999999999995")));
    assertThat(calls.get(0))
        .containsExactly(
            "cli",
            "securities",
            "prices",
            "--symbol",
            "smpl.si",
            "--end-date",
            "2026-12-30",
            "--limit",
            "1",
            "--vault",
            "/tmp/Test.bank8",
            "--format",
            "compact");
  }

  @Test
  void noLatestPriceWithoutHistory() {
    assertThat(recording("[]").latestPrice("smpl.si", LocalDate.of(2026, 12, 30))).isEmpty();
  }

  @Test
  void aFailedPriceImportKeepsTheClisTextAndNoFile() {
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          throw new IOException("exit code 1: Banktivity is currently open");
        });

    assertThatThrownBy(
            () -> service.importPrices("exgr", Map.of(LocalDate.of(2026, 12, 29), BigDecimal.ONE)))
        .isInstanceOfSatisfying(
            BanktivityException.class, e -> assertThat(BanktivityWriter.isVaultOpen(e)).isTrue())
        .hasMessageContaining("securities import-prices");
    assertThat(priceFileOf(calls.get(0))).doesNotExist();
  }

  @Test
  void recognisesOpenVaultRefusal() {
    assertThat(
            BanktivityWriter.isVaultOpen(
                new BanktivityException(
                    "banktivity-cli failed: exit code 1: Banktivity is currently open. Please"
                        + " close Banktivity before making changes")))
        .isTrue();
    assertThat(BanktivityWriter.isVaultOpen(new BanktivityException("Security not found")))
        .isFalse();
  }

  @Test
  void aFailureSaidOnStandardOutputIsKept() {
    assertThatThrownBy(() ->
            BanktivityCliServiceImpl.runProcess(
                List.of("/bin/sh", "-c", "echo Banktivity is currently open; exit 1")))
        .isInstanceOf(IOException.class)
        .hasMessage("exit code 1: Banktivity is currently open");
  }

  @Test
  void onlyThePriceImportIsAWrite() {
    assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "import-prices")))
        .isTrue();
    assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "list"))).isFalse();
    assertThat(BanktivityCliServiceImpl.isWrite(List.of("cli", "securities", "prices"))).isFalse();
  }

  @Test
  void recognisesTheRunningApp() {
    assertThat(
            BanktivityCliServiceImpl.isBanktivity(
                "/Applications/Banktivity.app/Contents/MacOS/Banktivity"))
        .isTrue();
    assertThat(BanktivityCliServiceImpl.isBanktivity("/Users/x/.local/bin/banktivity-cli"))
        .isFalse();
    assertThat(BanktivityCliServiceImpl.isBanktivity("")).isFalse();
  }

  @Test
  void readsEveryBankDescriptionAtOnce() {
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          if (command.contains("transactions")) return TRANSACTIONS;
          return "[{\"line\":88617,\"details\":\"FIRST\"},{\"line\":88617,\"details\":\"SECOND\"},"
              + "{\"line\":88700,\"details\":\"SHOP\"}]";
        });
    service.configure("cli", "/tmp/Test.bank8");

    var first = service.lines("ocbc-savings", LocalDate.of(2026, 12, 1));
    service.lines("ocbc-savings", LocalDate.of(2026, 12, 1));

    assertThat(first).extracting(l -> l.rawDetails()).containsExactly("FIRST", "SHOP");
    assertThat(calls).hasSize(3);
    assertThat(calls)
        .filteredOn(c -> c.contains("/tmp/Test.bank8/StoreContent/core.sql"))
        .singleElement()
        .satisfies(c -> assertThat(c).startsWith("/usr/bin/sqlite3", "-readonly", "-json"));
  }

  @Test
  void unreadableDescriptionsAreAFailure() {
    // without them, everything already in Banktivity would look new
    BanktivityCliServiceImpl service =
        configured(command -> {
          if (command.get(0).endsWith("sqlite3")) throw new IOException("no such table");
          return TRANSACTIONS;
        });
    service.configure("cli", "/tmp/Test.bank8");

    assertThatThrownBy(() -> service.lines("ocbc-savings", LocalDate.of(2026, 12, 1)))
        .isInstanceOf(BanktivityException.class)
        .hasMessageContaining("no such table");
  }

  @Test
  void noWriteReachesTheCliOnceTheShutdownBegan() {
    WriteGuard guard = new WriteGuard();
    BanktivityCliServiceImpl service =
        new BanktivityCliServiceImpl(
            command -> {
              calls.add(command);
              return "[]";
            },
            null,
            library,
            guard);
    service.configure("cli", "/tmp/Test.bank8");

    guard.stop();

    assertThatThrownBy(() -> service.delete(7)).hasMessageContaining("interrupted");
    assertThatThrownBy(
            () -> service.importPrices("s", Map.of(LocalDate.of(2027, 1, 1), BigDecimal.ONE)))
        .hasMessageContaining("interrupted");
    assertThat(calls).isEmpty();
    // reading is still fine
    service.accountNames();
    assertThat(calls).hasSize(1);
  }

  @Test
  void aWriteIsNotEndedByCtrlCNorByTheTerminalClosing() throws Exception {
    assertThat(signalled("transactions", "delete")).isEqualTo("done\n");
  }

  @Test
  void aReadStillEndsOnCtrlC() {
    assertThatThrownBy(() -> signalled("transactions", "get"))
        .isInstanceOf(ExecutionException.class)
        .hasMessageContaining("exit code");
  }

  @Test
  void aWritesArgumentsAreLeftAsTheyAre() throws Exception {
    Path cli = script("for a in \"$@\"; do printf '%s\\n' \"[$a]\"; done");
    List<String> arguments =
        List.of(
            "transactions", "delete", "a b", "\"q\"", "it's", "$HOME", "`id`", "$(id)", "", "*");

    List<String> command = new ArrayList<>(List.of(cli.toString()));
    command.addAll(arguments);

    assertThat(BanktivityCliServiceImpl.runProcess(command).lines())
        .containsExactlyElementsOf(arguments.stream().map(a -> "[" + a + "]").toList());
  }

  /**
   * Runs a script standing for the CLI, sends it SIGINT and SIGHUP while it waits, and returns what
   * it printed.
   */
  private String signalled(String noun, String verb) throws Exception {
    Path pid = library.resolve("pid");
    // waits in the shell itself, which a signal ends unless it is ignored
    Path cli =
        script(
            "echo $$ > '"
                + pid
                + ".new'; mv '"
                + pid
                + ".new' '"
                + pid
                + "'\n"
                + "read -t 2 line\necho done");
    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<String> output =
          executor.submit(
              () -> BanktivityCliServiceImpl.runProcess(List.of(cli.toString(), noun, verb)));
      for (int i = 0; !Files.exists(pid) && i < 500; i++) Thread.sleep(10);
      Thread.sleep(200);
      for (String signal : List.of("-INT", "-HUP")) {
        new ProcessBuilder("/bin/kill", signal, Files.readString(pid).trim()).start().waitFor();
      }
      return output.get(30, TimeUnit.SECONDS);
    }
  }

  /** In bash, as Linux's sh has no "read -t". */
  private Path script(String body) throws IOException {
    Path script = Files.writeString(library.resolve("cli.sh"), "#!/bin/bash\n" + body + "\n");
    assertThat(script.toFile().setExecutable(true)).isTrue();
    return script;
  }

  /** The temporary file becomes a folder with something in it, which can't be deleted as a file. */
  private static void makeUndeletable(List<String> command) throws IOException {
    Path file = null;
    for (int i = 0; i < command.size(); i++) {
      if (command.get(i).startsWith("--file=")) file = Path.of(command.get(i).substring(7));
      if (command.get(i).equals("--file")) file = Path.of(command.get(i + 1));
    }
    Files.delete(file);
    Files.createDirectory(file);
    Files.writeString(file.resolve("inside"), "");
  }

  @Test
  void aTemporaryFileThatStaysDoesNotHideWhatWasImported(CapturedOutput output) {
    BanktivityCliServiceImpl service =
        configured(command -> {
          makeUndeletable(command);
          return command.contains("import") ? "[{\"id\":7}]" : "{\"imported\":1}";
        });
    NewTransaction shop =
        new NewTransaction(
            LocalDate.of(2027, 1, 1),
            "shop",
            null,
            List.of(new NewTransaction.Line("card", BigDecimal.ONE.negate(), "SHOP")));

    assertThat(service.importAll(List.of(shop))).containsExactly(7L);
    assertThat(service.importPrices("s", Map.of(LocalDate.of(2027, 1, 1), BigDecimal.ONE)))
        .isEqualTo(new ImportResult(1, 0, 0));

    assertThat(output).contains("Could not delete the temporary file");
  }

  @Test
  void importsAPurchaseAndAFeePaidBySellingUnits() throws IOException {
    BigDecimal price = new BigDecimal("1.25");
    LocalDate day = LocalDate.of(2026, 12, 14);
    NewTransaction purchase =
        new NewTransaction(
            day,
            "Buy EXIN",
            null,
            List.of(
                new NewTransaction.Line(
                    "policy",
                    new BigDecimal("-2000"),
                    "Net Investment Premium",
                    new NewTransaction.Security(
                        "EXIN", new BigDecimal("1600"), price, BigDecimal.ZERO))));
    NewTransaction fee =
        new NewTransaction(
            day,
            "Policy fee EXIN",
            12L,
            List.of(
                new NewTransaction.Line(
                    "policy",
                    new BigDecimal("-50"),
                    "Policy Fee",
                    NewTransaction.Security.paidOut("EXIN", new BigDecimal("40"), price))));

    JsonNode file = imported(List.of(purchase, fee), "[{\"id\":7},{\"id\":8}]", new ArrayList<>());

    assertThat(file)
        .isEqualTo(
            new ObjectMapper()
                .readTree(
                    """
                    [{"date":"2026-12-14","title":"Buy EXIN","transaction_type":"buy",
                      "line_items":[{"account_name":"policy","amount":-2000,"cleared":true,
                        "details":"Net Investment Premium","match":"new",
                        "security":{"symbol":"EXIN","shares":1600,"price_per_share":1.25,"fee":0}}]},
                     {"date":"2026-12-14","title":"Policy fee EXIN","transaction_type":"sell",
                      "line_items":[{"account_name":"policy","amount":-50,"cleared":true,
                        "details":"Policy Fee","match":"new",
                        "security":{"symbol":"EXIN","shares":40,"price_per_share":1.25,"fee":0}},
                       {"account_id":12,"amount":50}]}]
                    """));
  }

  @Test
  void knowsWhetherTheCliCanImportFees() {
    String help = "USAGE: transactions import --file <file>";
    assertThat(recording(help + " {\"account_name\": \"Fees\"}").canImportFees()).isTrue();
    assertThat(recording(help + " Shares and Fees are positive").canImportFees()).isFalse();
  }

  @Test
  void readsTheTradesOfOneAccount() {
    BanktivityCliServiceImpl service =
        recording(
            """
            [{"id":3,"accountName":"policy","amount":-2000,"date":"2026-12-16","shares":1600.0,
              "symbol":"EXIN","type":"Buy"},
             {"id":4,"accountName":"funds","amount":50,"date":"2026-12-14","shares":-40,
              "symbol":"EXIN","type":"Sell"}]
            """);

    assertThat(service.trades("policy", LocalDate.of(2026, 11, 1)))
        .singleElement()
        .satisfies(t -> {
          assertThat(t.date()).isEqualTo("2026-12-16");
          assertThat(t.symbol()).isEqualTo("EXIN");
          assertThat(t.units()).isEqualByComparingTo("1600");
          assertThat(t.amount()).isEqualByComparingTo("-2000");
        });
    assertThat(calls.get(0)).containsSequence("securities", "trades", "--start-date", "2026-11-01");
  }

  @Test
  void importsAReinvestedDividend() throws IOException {
    NewTransaction dividend =
        new NewTransaction(
            LocalDate.of(2026, 12, 31),
            "Dividend EXGR",
            12L,
            List.of(
                new NewTransaction.Line(
                    "pension",
                    new BigDecimal("30"),
                    "Regular AMC",
                    NewTransaction.Security.reinvested(
                        "EXGR", new BigDecimal("25"), new BigDecimal("1.2")))));

    JsonNode file = imported(List.of(dividend), "[{\"id\":7}]", new ArrayList<>());

    assertThat(file)
        .isEqualTo(
            new ObjectMapper()
                .readTree(
                    """
                    [{"date":"2026-12-31","title":"Dividend EXGR","transaction_type":"dividend",
                      "line_items":[{"account_name":"pension","amount":30,"cleared":true,
                        "details":"Regular AMC","match":"new",
                        "security":{"symbol":"EXGR","shares":25,"price_per_share":1.2,"fee":0}},
                       {"account_id":12,"amount":-30}]}]
                    """));
  }

  @Test
  void knowsWhetherTheCliCanImportReinvestedDividends() {
    String help = "USAGE: transactions import --file <file>";
    assertThat(recording(help + " A reinvested dividend has").canImportReinvested()).isTrue();
    assertThat(recording(help).canImportReinvested()).isFalse();
  }

  @Test
  void matchesAndUnmatchesALine() throws IOException {
    List<String> files = new ArrayList<>();
    BanktivityCliServiceImpl service =
        configured(command -> {
          calls.add(command);
          files.add(Files.readString(fileOf(command)));
          return "[]";
        });

    service.match(7, new BigDecimal("-12.50"), LocalDate.of(2026, 11, 23), "ECH \"LOAN\" 1");
    service.unmatch(7, "ECH \"LOAN\" 1");

    assertThat(calls.get(0)).startsWith("cli", "transactions", "match");
    assertThat(calls.get(1)).startsWith("cli", "transactions", "unmatch");
    ObjectMapper json = new ObjectMapper();
    assertThat(json.readTree(files.get(0)))
        .isEqualTo(
            json.readTree(
                """
                [{"line_item_id":7,"amount":-12.50,"date":"2026-11-23","details":"ECH \\"LOAN\\" 1"}]
                """));
    assertThat(json.readTree(files.get(1)))
        .isEqualTo(json.readTree("[{\"line_item_id\":7,\"details\":\"ECH \\\"LOAN\\\" 1\"}]"));
    assertThat(calls).allMatch(BanktivityCliServiceImpl::isWrite);
    assertThat(calls).noneMatch(c -> Files.exists(fileOf(c)));
  }

  @Test
  void knowsWhetherTheCliCanMatch() {
    assertThat(configured(command -> "[{\"line_item_id\": 1234}]").canMatch()).isTrue();
    assertThat(configured(command -> "OVERVIEW: Transaction operations").canMatch()).isFalse();
    assertThat(
            configured(
                    command -> {
                      throw new IOException("exit code 64");
                    })
                .canMatch())
        .isFalse();
  }

  @Test
  void descriptionsAreReadAgainOnceALineIsMatched() {
    BanktivityCliServiceImpl service = service(DETAILS);
    LocalDate from = LocalDate.of(2026, 12, 20);
    LocalDate to = LocalDate.of(2026, 12, 31);
    Set<BigDecimal> amounts = Set.of(new BigDecimal("-500.00"));
    service.findEntries("ocbc-savings", from, to, amounts);
    service.match(7, BigDecimal.ONE, from, "ECH LOAN 1");
    calls.clear();

    service.findEntries("ocbc-savings", from, to, amounts);

    assertThat(calls).hasSize(2);
  }
}
