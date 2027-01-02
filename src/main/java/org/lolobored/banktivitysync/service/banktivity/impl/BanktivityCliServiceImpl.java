package org.lolobored.banktivitysync.service.banktivity.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.ImportRule;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.banktivity.ScheduledTransaction;
import org.lolobored.banktivitysync.model.banktivity.Security;
import org.lolobored.banktivitysync.model.banktivity.StoredPrice;
import org.lolobored.banktivitysync.model.banktivity.StoredTransaction;
import org.lolobored.banktivitysync.model.banktivity.TransactionTemplate;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Uses Banktivity through banktivity-cli (github.com/david00769/banktivity-swift-mcp). Every call
 * runs with BANKTIVITY_STORE_READ_ONLY=1, except those that an import or its undo needs, and the
 * import of security prices. Only the banks' descriptions are read from the vault directly, all at
 * once.
 */
@Service
public class BanktivityCliServiceImpl implements BanktivityService, BanktivityWriter {

  static final String DEFAULT_CLI_NAME = "banktivity-cli";
  private static final long TIMEOUT_SECONDS = 60;
  private static final long WRITE_TIMEOUT_SECONDS = 600;
  private static final Set<String> WRITES =
      Set.of(
          "transactions import",
          "transactions match",
          "transactions unmatch",
          "transactions delete",
          "securities import-prices");

  /** Part of macOS. */
  private static final String SQLITE = "/usr/bin/sqlite3";

  private static final String ALL_DETAILS =
      "select ZPLINEITEM as line, ZPDETAILS as details from ZLINEITEMSOURCE"
          + " where ZPLINEITEM is not null and trim(coalesce(ZPDETAILS, '')) <> '' order by Z_PK";

  /** Where Banktivity 10 keeps its vaults, each in a folder of its own. */
  private static final Path DEFAULT_VAULTS =
      Path.of(
          System.getProperty("user.home"),
          "Library/Group Containers/group.com.iggsoftware.banktivity.library",
          "IGGFinance/production/Documents");

  /** Runs a command and returns its standard output. */
  @FunctionalInterface
  interface CommandRunner {
    String run(List<String> command) throws IOException;
  }

  private final Logger logger = LoggerFactory.getLogger(BanktivityCliServiceImpl.class);
  private final ObjectMapper objectMapper =
      new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  private final CommandRunner runner;
  private final String environmentVault;
  private final Path library;
  private final WriteGuard guard;

  private String cliPath;
  private String vaultPath;

  /** The bank's description by line id, or null until it is read. */
  private Map<String, String> allDetails;

  /** The cash of each trade by transaction id and account, or null until it is read. */
  private Map<String, BigDecimal> tradeAmounts;

  @Autowired
  public BanktivityCliServiceImpl(WriteGuard guard) {
    this.runner = BanktivityCliServiceImpl::runProcess;
    this.environmentVault = System.getenv("BANKTIVITY_FILE_PATH");
    this.library = DEFAULT_VAULTS;
    this.guard = guard;
    this.cliPath = defaultCliPath();
  }

  BanktivityCliServiceImpl(CommandRunner runner, String environmentVault, Path library) {
    this(runner, environmentVault, library, new WriteGuard());
  }

  BanktivityCliServiceImpl(
      CommandRunner runner, String environmentVault, Path library, WriteGuard guard) {
    this.runner = runner;
    this.environmentVault = environmentVault;
    this.library = library;
    this.guard = guard;
    this.cliPath = DEFAULT_CLI_NAME;
  }

  @Override
  public void configure(String cliPath, String vaultPath) {
    this.cliPath = cliPath != null && !cliPath.isBlank() ? cliPath : defaultCliPath();
    this.vaultPath = vaultPath != null && !vaultPath.isBlank() ? vaultPath : null;
    this.allDetails = null;
    this.tradeAmounts = null;
  }

  @Override
  public Set<String> accountNames() {
    Set<String> names = new TreeSet<>();
    for (JsonNode account : call("accounts", "list")) {
      names.add(account.path("name").asText());
    }
    return names;
  }

  @Override
  public List<BanktivityEntry> findEntries(
      String accountName, LocalDate from, LocalDate to, Set<BigDecimal> amountsOfInterest) {

    Set<BigDecimal> wanted =
        amountsOfInterest.stream()
            .map(BanktivityCliServiceImpl::normalizeAmount)
            .collect(Collectors.toSet());

    JsonNode transactions =
        call(
            "transactions",
            "list",
            "--account-name",
            accountName,
            "--start-date",
            from.toString(),
            "--end-date",
            to.toString());

    List<BanktivityEntry> entries = new ArrayList<>();
    for (JsonNode transaction : transactions) {
      LocalDate date = LocalDate.parse(transaction.path("date").asText());
      String title = transaction.path("title").asText(null);
      for (JsonNode line : transaction.path("lineItems")) {
        if (!accountName.equals(line.path("accountName").asText())) continue;
        BigDecimal amount = amountOf(transaction, line);
        String memo = memoOf(line);
        String rawDetails =
            memo != null
                ? memo
                : wanted.contains(amount) ? rawDetails(line.path("id").asText()) : null;
        entries.add(
            new BanktivityEntry(
                date,
                amount,
                title,
                rawDetails,
                line.path("id").asLong(),
                line.path("cleared").asBoolean()));
      }
    }
    logger.info(
        "Banktivity account [{}]: {} lines between {} and {}",
        accountName,
        entries.size(),
        from,
        to);
    return entries;
  }

  @Override
  public List<BanktivityLine> lines(String accountName, LocalDate from) {
    JsonNode transactions =
        call(
            "transactions", "list", "--account-name", accountName, "--start-date", from.toString());
    List<BanktivityLine> lines = new ArrayList<>();
    for (JsonNode transaction : transactions) {
      LocalDate date = LocalDate.parse(transaction.path("date").asText());
      String title = transaction.path("title").asText("");
      List<String> others = new ArrayList<>();
      List<JsonNode> mine = new ArrayList<>();
      for (JsonNode line : transaction.path("lineItems")) {
        if (accountName.equals(line.path("accountName").asText())) mine.add(line);
        else others.add(line.path("accountName").asText());
      }
      for (JsonNode line : mine) {
        BigDecimal amount = amountOf(transaction, line);
        String lineId = line.path("id").asText();
        String memo = memoOf(line);
        lines.add(
            new BanktivityLine(
                date,
                amount,
                title,
                List.copyOf(others),
                memo != null ? memo : rawDetails(lineId)));
      }
    }
    logger.info("Banktivity account [{}]: {} lines since {}", accountName, lines.size(), from);
    return lines;
  }

  @Override
  public List<ImportRule> importRules() {
    List<ImportRule> rules = new ArrayList<>();
    for (JsonNode r : call("import-rules", "list")) {
      rules.add(
          new ImportRule(
              r.path("id").asLong(),
              r.path("pattern").asText(),
              r.path("templateId").asLong(),
              r.path("templateTitle").asText("")));
    }
    return rules;
  }

  @Override
  public List<TransactionTemplate> templates() {
    List<TransactionTemplate> templates = new ArrayList<>();
    for (JsonNode t : call("templates", "list")) {
      List<String> accountIds = new ArrayList<>();
      for (JsonNode line : t.path("lineItems")) accountIds.add(line.path("accountId").asText());
      templates.add(
          new TransactionTemplate(t.path("id").asLong(), t.path("title").asText(""), accountIds));
    }
    return templates;
  }

  @Override
  public List<Category> categories() {
    List<Category> categories = new ArrayList<>();
    for (JsonNode c : call("categories", "list")) {
      categories.add(
          new Category(
              c.path("id").asLong(),
              c.path("name").asText(),
              c.path("fullName").asText(),
              c.path("uniqueId").asText(),
              c.path("type").asText(null)));
    }
    return categories;
  }

  @Override
  public List<ScheduledTransaction> scheduledTransactions() {
    List<ScheduledTransaction> schedules = new ArrayList<>();
    for (JsonNode s : call("scheduled", "list")) {
      schedules.add(
          new ScheduledTransaction(
              s.path("id").asLong(),
              s.path("recurringTransactionId").asLong(),
              normalizeAmount(s.path("amount").decimalValue()),
              s.path("templateId").asLong(),
              s.path("templateTitle").asText("")));
    }
    return schedules;
  }

  @Override
  public boolean isOpen() {
    return ProcessHandle.allProcesses()
        .map(p -> p.info().command().orElse(""))
        .anyMatch(BanktivityCliServiceImpl::isBanktivity);
  }

  static boolean isBanktivity(String command) {
    return command.endsWith("/MacOS/Banktivity");
  }

  @Override
  public Path vault() {
    if (vaultPath != null) return Path.of(vaultPath);
    if (environmentVault != null && !environmentVault.isBlank()) return Path.of(environmentVault);
    try (Stream<Path> files = Files.walk(library, 2)) {
      List<Path> vaults =
          files.filter(p -> p.toString().endsWith(".bank8") && Files.isDirectory(p)).toList();
      if (vaults.size() == 1) return vaults.get(0);
      throw new BanktivityException(
          vaults.size() + " vaults in " + library + ", set --banktivity-vault", null);
    } catch (IOException | UncheckedIOException e) {
      throw new BanktivityException(
          "cannot look for the vault (" + e.getMessage() + "), set --banktivity-vault", e);
    }
  }

  @Override
  public boolean canImport() {
    return importHelp().contains("--file");
  }

  @Override
  public boolean canImportIncome() {
    return importHelp().contains("\"income\"");
  }

  @Override
  public boolean canImportFees() {
    return importHelp().contains("\"Fees\"");
  }

  @Override
  public boolean canImportReinvested() {
    return importHelp().contains("reinvested");
  }

  @Override
  public boolean canMatch() {
    try {
      // an older one answers with the help of "transactions"
      return runner
          .run(List.of(cliPath, "transactions", "match", "--help"))
          .contains("line_item_id");
    } catch (IOException e) {
      return false;
    }
  }

  @Override
  public void match(long lineId, BigDecimal amount, LocalDate date, String details) {
    ArrayNode input = objectMapper.createArrayNode();
    input
        .addObject()
        .put("line_item_id", lineId)
        .put("amount", amount)
        .put("date", date.toString())
        .put("details", details);
    callWithFile("match", input);
  }

  @Override
  public void unmatch(long lineId, String details) {
    ArrayNode input = objectMapper.createArrayNode();
    input.addObject().put("line_item_id", lineId).put("details", details);
    callWithFile("unmatch", input);
  }

  /** A command of "transactions" that reads what to do from a file. */
  private JsonNode callWithFile(String command, ArrayNode input) {
    try {
      Path file = Files.createTempFile("banktivity-sync-" + command, ".json");
      try {
        Files.writeString(file, objectMapper.writeValueAsString(input));
        return call("transactions", command, "--file=" + file);
      } finally {
        // it may have changed them, even if it failed
        allDetails = null;
        deleteTemporary(file);
      }
    } catch (IOException e) {
      throw new BanktivityException(
          "cannot write the file to " + command + ": " + e.getMessage(), e);
    }
  }

  /** Empty when the CLI can't be run. */
  private String importHelp() {
    try {
      return runner.run(List.of(cliPath, "transactions", "import", "--help"));
    } catch (IOException e) {
      return "";
    }
  }

  @Override
  public List<Long> importAll(List<NewTransaction> transactions) {
    ArrayNode input = objectMapper.createArrayNode();
    transactions.forEach(t -> addTo(input, t));
    JsonNode created = callWithFile("import", input);
    tradeAmounts = null;
    List<Long> ids = new ArrayList<>();
    for (JsonNode t : created) ids.add(t.path("id").asLong());
    if (ids.size() != transactions.size() || ids.contains(0L)) {
      throw new BanktivityException("banktivity-cli didn't say what it created", null);
    }
    return ids;
  }

  /** What was written to Banktivity is done, whether the file goes away or not. */
  private void deleteTemporary(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      logger.warn(
          "Could not delete the temporary file [{}] ({})", file, e.getClass().getSimpleName());
    }
  }

  private static void addTo(ArrayNode input, NewTransaction transaction) {
    BigDecimal total =
        transaction.lines().stream()
            .map(NewTransaction.Line::amount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    String type = typeOf(transaction, total);
    ArrayNode lines =
        input
            .addObject()
            .put("date", transaction.date().toString())
            .put("title", transaction.title())
            .put("transaction_type", type)
            .putArray("line_items");
    for (NewTransaction.Line line : transaction.lines()) {
      NewTransaction.Security security = line.security();
      // like Banktivity, which matches the second download to the transfer the first one created
      String match = lines.isEmpty() ? "new" : "matched";
      ObjectNode node =
          lines
              .addObject()
              .put("account_name", line.account())
              .put("amount", line.amount())
              .put("cleared", line.memo() != null || hasIncome(security));
      if (line.memo() != null) node.put("details", line.memo()).put("match", match);
      if (security == null) continue;
      ObjectNode securityNode = node.putObject("security").put("symbol", security.symbol());
      if (security.units() != null) {
        securityNode
            .put("shares", security.units())
            .put("price_per_share", security.price())
            .put("fee", security.fee());
      }
      if (hasIncome(security)) securityNode.put("income", security.income());
    }
    if (transaction.categoryId() != null) {
      lines.addObject().put("account_id", transaction.categoryId()).put("amount", total.negate());
    }
  }

  /** Whether it is a dividend whose cash went to another account. */
  private static boolean hasIncome(NewTransaction.Security security) {
    return security != null && security.income() != null;
  }

  private static String typeOf(NewTransaction transaction, BigDecimal total) {
    if (transaction.lines().stream().anyMatch(line -> hasIncome(line.security()))) {
      return "dividend";
    }
    if (transaction.lines().size() > 1) return "transfer";
    NewTransaction.Security security = transaction.lines().get(0).security();
    if (security == null) return total.signum() < 0 ? "withdrawal" : "deposit";
    if (security.units() == null || security.reinvested()) return "dividend";
    if (security.paidOut()) return "sell";
    return total.signum() < 0 ? "buy" : "sell";
  }

  @Override
  public List<BanktivityTrade> trades(String accountName, LocalDate from) {
    List<BanktivityTrade> trades = new ArrayList<>();
    for (JsonNode trade : call("securities", "trades", "--start-date", from.toString())) {
      if (!accountName.equals(trade.path("accountName").asText())) continue;
      trades.add(
          new BanktivityTrade(
              LocalDate.parse(trade.path("date").asText()),
              trade.path("symbol").asText(),
              trade.path("shares").decimalValue(),
              normalizeAmount(trade.path("amount").decimalValue())));
    }
    return trades;
  }

  @Override
  public InvestmentPosition position(String accountName) {
    BigDecimal cash =
        normalizeAmount(
            call("accounts", "balance", "--account-name", accountName)
                .path("balance")
                .decimalValue());
    Map<String, BigDecimal> units = new HashMap<>();
    for (JsonNode holding : call("securities", "holdings")) {
      if (!accountName.equals(holding.path("accountName").asText())) continue;
      units.merge(
          holding.path("symbol").asText(), holding.path("shares").decimalValue(), BigDecimal::add);
    }
    return new InvestmentPosition(cash, units);
  }

  @Override
  public List<Security> securities() {
    List<Security> securities = new ArrayList<>();
    for (JsonNode s : call("securities", "list")) {
      securities.add(
          new Security(
              s.path("symbol").asText(), s.path("name").asText(), s.path("currency").asText()));
    }
    return securities;
  }

  @Override
  public Optional<StoredPrice> latestPrice(String symbol, LocalDate date) {
    JsonNode prices =
        call(
            "securities",
            "prices",
            "--symbol",
            symbol,
            "--end-date",
            date.toString(),
            "--limit",
            "1");
    if (prices.isEmpty()) return Optional.empty();
    JsonNode latest = prices.get(0);
    return Optional.of(
        new StoredPrice(
            LocalDate.parse(latest.path("date").asText()),
            new BigDecimal(latest.path("closePrice").asText())));
  }

  @Override
  public ImportResult importPrices(String symbol, Map<LocalDate, BigDecimal> prices) {
    StringBuilder csv = new StringBuilder("date,close\n");
    new TreeMap<>(prices)
        .forEach((date, price) ->
            csv.append(date)
                .append(',')
                .append(price.stripTrailingZeros().toPlainString())
                .append('\n'));
    JsonNode result;
    try {
      Path file = Files.createTempFile("banktivity-sync-prices", ".csv");
      try {
        Files.writeString(file, csv);
        result =
            call(
                "securities",
                "import-prices",
                "--symbol",
                symbol,
                "--file",
                file.toString(),
                "--update-existing");
      } finally {
        deleteTemporary(file);
      }
    } catch (IOException e) {
      throw new BanktivityException("cannot write the prices to import: " + e.getMessage(), e);
    }
    return new ImportResult(
        result.path("imported").asInt(),
        result.path("updated").asInt(),
        result.path("skipped").asInt());
  }

  /**
   * A line's amount in its account. The CLI lists the cash of a trade entered in Banktivity as 0:
   * only its list of trades has it.
   */
  private BigDecimal amountOf(JsonNode transaction, JsonNode line) {
    BigDecimal amount = normalizeAmount(line.path("accountAmount").decimalValue());
    String account = line.path("accountName").asText();
    if (amount.signum() != 0 || account.isEmpty()) return amount;
    if (tradeAmounts == null) {
      Map<String, BigDecimal> amounts = new HashMap<>();
      for (JsonNode trade : call("securities", "trades")) {
        amounts.merge(
            trade.path("id").asText() + " " + trade.path("accountName").asText(),
            normalizeAmount(trade.path("amount").decimalValue()),
            BigDecimal::add);
      }
      tradeAmounts = amounts;
    }
    return tradeAmounts.getOrDefault(transaction.path("id").asText() + " " + account, amount);
  }

  @Override
  public Optional<StoredTransaction> find(long transactionId) {
    JsonNode found;
    try {
      found = call("transactions", "get", String.valueOf(transactionId));
    } catch (BanktivityException e) {
      if (e.getMessage().contains("[not_found]")) return Optional.empty();
      throw e;
    }
    List<NewTransaction.Line> lines = new ArrayList<>();
    for (JsonNode line : found.path("lineItems")) {
      lines.add(
          new NewTransaction.Line(
              line.path("accountName").asText(),
              amountOf(found, line),
              line.path("memo").asText(null)));
    }
    return Optional.of(
        new StoredTransaction(
            found.path("id").asLong(),
            LocalDate.parse(found.path("date").asText()),
            found.path("title").asText(""),
            lines));
  }

  @Override
  public void delete(long transactionId) {
    call("transactions", "delete", String.valueOf(transactionId));
  }

  /** The only commands allowed to write; every other one runs with the read-only guard. */
  static boolean isWrite(List<String> command) {
    return command.size() > 2 && WRITES.contains(command.get(1) + " " + command.get(2));
  }

  /**
   * Version 2027.1.4 kept the bank's description in the memo of the account's line, as it couldn't
   * write an import record. The transaction's note is never read: it holds your own notes.
   */
  private static String memoOf(JsonNode line) {
    String memo = line.path("memo").asText(null);
    return memo != null && !memo.isBlank() ? memo : null;
  }

  /** The bank's original description for a line item, or null for a manual entry. */
  private String rawDetails(String lineItemId) {
    if (allDetails == null) allDetails = readAllDetails();
    return allDetails.get(lineItemId);
  }

  /**
   * One read-only query on the vault's database, as the CLI doesn't give the descriptions. A
   * failure isn't ignored: without them, everything already in Banktivity would look new.
   */
  private Map<String, String> readAllDetails() {
    String database = vault().resolve("StoreContent/core.sql").toString();
    Map<String, String> details = new HashMap<>();
    try {
      String json = runner.run(List.of(SQLITE, "-readonly", "-json", database, ALL_DETAILS));
      // sqlite3 prints nothing at all when there are no rows
      if (json.isBlank()) return details;
      for (JsonNode row : objectMapper.readTree(json)) {
        details.putIfAbsent(row.path("line").asText(), row.path("details").asText());
      }
      return details;
    } catch (IOException e) {
      throw new BanktivityException("cannot read the bank descriptions: " + e.getMessage(), e);
    }
  }

  /**
   * Always names the vault: the CLI doesn't look for it, and what is read, copied and changed has
   * to be the same one.
   */
  private JsonNode call(String... arguments) {
    String vault = vault().toString();
    List<String> command = new ArrayList<>();
    command.add(cliPath);
    command.addAll(List.of(arguments));
    command.add("--vault");
    command.add(vault);
    command.add("--format");
    command.add("compact");
    try {
      String output =
          isWrite(command) ? guard.write(() -> runner.run(command)) : runner.run(command);
      return objectMapper.readTree(output);
    } catch (IOException e) {
      throw new BanktivityException(
          "banktivity-cli failed (" + shown(command, arguments) + "): " + e.getMessage(), e);
    }
  }

  /** The rest of a write is the name of a temporary file. */
  private static String shown(List<String> command, String... arguments) {
    return isWrite(command) ? arguments[0] + " " + arguments[1] : String.join(" ", arguments);
  }

  static BigDecimal normalizeAmount(BigDecimal amount) {
    return amount.setScale(2, RoundingMode.HALF_UP);
  }

  static String defaultCliPath() {
    // launchd jobs don't have ~/.local/bin on their PATH, where the release installs the CLI
    File local = new File(System.getProperty("user.home"), ".local/bin/" + DEFAULT_CLI_NAME);
    return local.canExecute() ? local.getAbsolutePath() : DEFAULT_CLI_NAME;
  }

  /**
   * A terminal's Ctrl-C goes to the CLI too, which could then die after writing and before saying
   * what it wrote. The shell ignores the signals, which stays so in the program it becomes.
   */
  private static List<String> ignoringSignals(List<String> command) {
    List<String> shell =
        new ArrayList<>(List.of("/bin/sh", "-c", "trap \"\" INT HUP; exec \"$@\"", "sh"));
    shell.addAll(command);
    return shell;
  }

  static String runProcess(List<String> command) throws IOException {
    ProcessBuilder builder =
        new ProcessBuilder(isWrite(command) ? ignoringSignals(command) : command);
    if (isWrite(command)) builder.environment().remove("BANKTIVITY_STORE_READ_ONLY");
    else builder.environment().put("BANKTIVITY_STORE_READ_ONLY", "1");
    File stderrFile = File.createTempFile("banktivity-cli", ".err");
    builder.redirectError(stderrFile);
    try {
      Process process = builder.start();
      String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      long timeout = isWrite(command) ? WRITE_TIMEOUT_SECONDS : TIMEOUT_SECONDS;
      if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IOException("timed out after " + timeout + "s");
      }
      if (process.exitValue() != 0) {
        String stderr =
            new String(
                    java.nio.file.Files.readAllBytes(stderrFile.toPath()), StandardCharsets.UTF_8)
                .trim();
        throw new IOException(
            "exit code "
                + process.exitValue()
                + ": "
                + (stderr.isEmpty() ? stdout.trim() : stderr));
      }
      return stdout;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", e);
    } finally {
      stderrFile.delete();
    }
  }
}
