package org.lolobored.bankstatements.service.banktivity.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.lolobored.bankstatements.model.BanktivityEntry;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.NewTransaction;
import org.lolobored.bankstatements.model.banktivity.ScheduledTransaction;
import org.lolobored.bankstatements.model.banktivity.StoredTransaction;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.banktivity.BanktivityWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Uses Banktivity through banktivity-cli (github.com/david00769/banktivity-swift-mcp). Every call
 * runs with BANKTIVITY_STORE_READ_ONLY=1, except those that an import or its undo needs. Only the
 * banks' descriptions are read from the vault directly, all at once.
 */
@Service
public class BanktivityCliServiceImpl implements BanktivityService, BanktivityWriter {

  static final String DEFAULT_CLI_NAME = "banktivity-cli";
  private static final long TIMEOUT_SECONDS = 60;
  private static final long WRITE_TIMEOUT_SECONDS = 600;
  private static final int PARALLEL_READS = 8;
  private static final Set<String> WRITES = Set.of("transactions import", "transactions delete");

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

  private String cliPath;
  private String vaultPath;

  /** The bank's description by line id, read once. Empty when it has to be asked line by line. */
  private Optional<Map<String, String>> allDetails;

  public BanktivityCliServiceImpl() {
    this.runner = BanktivityCliServiceImpl::runProcess;
    this.cliPath = defaultCliPath();
  }

  BanktivityCliServiceImpl(CommandRunner runner) {
    this.runner = runner;
    this.cliPath = DEFAULT_CLI_NAME;
  }

  @Override
  public void configure(String cliPath, String vaultPath) {
    this.cliPath = cliPath != null && !cliPath.isBlank() ? cliPath : defaultCliPath();
    this.vaultPath = vaultPath != null && !vaultPath.isBlank() ? vaultPath : null;
    this.allDetails = null;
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
        BigDecimal amount = normalizeAmount(line.path("accountAmount").decimalValue());
        String memo = memoOf(line);
        String rawDetails =
            memo != null
                ? memo
                : wanted.contains(amount) ? rawDetails(line.path("id").asText()) : null;
        entries.add(new BanktivityEntry(date, amount, title, rawDetails));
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
    List<java.util.concurrent.Callable<BanktivityLine>> reads = new ArrayList<>();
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
        BigDecimal amount = normalizeAmount(line.path("accountAmount").decimalValue());
        String lineId = line.path("id").asText();
        String memo = memoOf(line);
        reads.add(() ->
            new BanktivityLine(
                date,
                amount,
                title,
                List.copyOf(others),
                memo != null ? memo : rawDetails(lineId)));
      }
    }
    // one read-only CLI call per line if they can't be read at once: run several together
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(PARALLEL_READS);
    try {
      List<BanktivityLine> lines = new ArrayList<>();
      for (var future : pool.invokeAll(reads)) lines.add(future.get());
      logger.info("Banktivity account [{}]: {} lines since {}", accountName, lines.size(), from);
      return lines;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new BanktivityException("interrupted while reading " + accountName, e);
    } catch (java.util.concurrent.ExecutionException e) {
      throw e.getCause() instanceof BanktivityException be
          ? be
          : new BanktivityException("reading " + accountName + " failed", e.getCause());
    } finally {
      pool.shutdownNow();
    }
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
    String fromEnvironment = System.getenv("BANKTIVITY_FILE_PATH");
    if (fromEnvironment != null && !fromEnvironment.isBlank()) return Path.of(fromEnvironment);
    try (Stream<Path> files = Files.walk(DEFAULT_VAULTS, 2)) {
      List<Path> vaults = files.filter(p -> p.toString().endsWith(".bank8")).toList();
      if (vaults.size() == 1) return vaults.get(0);
      throw new BanktivityException(
          vaults.size() + " vaults in " + DEFAULT_VAULTS + ", set --banktivity-vault", null);
    } catch (IOException | UncheckedIOException e) {
      throw new BanktivityException(
          "cannot look for the vault (" + e.getMessage() + "), set --banktivity-vault", e);
    }
  }

  @Override
  public boolean canImport() {
    try {
      return runner.run(List.of(cliPath, "transactions", "import", "--help")).contains("--file");
    } catch (IOException e) {
      return false;
    }
  }

  @Override
  public List<Long> importAll(List<NewTransaction> transactions) {
    ArrayNode input = objectMapper.createArrayNode();
    transactions.forEach(t -> addTo(input, t));
    JsonNode created;
    try {
      Path file = Files.createTempFile("bank-statements-import", ".json");
      try {
        Files.writeString(file, objectMapper.writeValueAsString(input));
        created = write("transactions", "import", "--file=" + file);
      } finally {
        Files.deleteIfExists(file);
      }
    } catch (IOException e) {
      throw new BanktivityException("cannot write the file to import: " + e.getMessage(), e);
    }
    List<Long> ids = new ArrayList<>();
    for (JsonNode t : created) ids.add(t.path("id").asLong());
    if (ids.size() != transactions.size() || ids.contains(0L)) {
      throw new BanktivityException("banktivity-cli didn't say what it created", null);
    }
    return ids;
  }

  private static void addTo(ArrayNode input, NewTransaction transaction) {
    BigDecimal total =
        transaction.lines().stream()
            .map(NewTransaction.Line::amount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);
    String type =
        transaction.lines().size() > 1 ? "transfer" : total.signum() < 0 ? "withdrawal" : "deposit";
    ArrayNode lines =
        input
            .addObject()
            .put("date", transaction.date().toString())
            .put("title", transaction.title())
            .put("transaction_type", type)
            .putArray("line_items");
    for (NewTransaction.Line line : transaction.lines()) {
      // like Banktivity, which matches the second download to the transfer the first one created
      String match = lines.isEmpty() ? "new" : "matched";
      lines
          .addObject()
          .put("account_name", line.account())
          .put("amount", line.amount())
          .put("cleared", true)
          .put("details", line.memo())
          .put("match", match);
    }
    if (transaction.categoryId() != null) {
      lines.addObject().put("account_id", transaction.categoryId()).put("amount", total.negate());
    }
  }

  @Override
  public Optional<StoredTransaction> find(long transactionId) {
    JsonNode found;
    try {
      found = callVault(vaultPath, "transactions", "get", String.valueOf(transactionId));
    } catch (BanktivityException e) {
      if (e.getMessage().contains("[not_found]")) return Optional.empty();
      throw e;
    }
    List<NewTransaction.Line> lines = new ArrayList<>();
    for (JsonNode line : found.path("lineItems")) {
      lines.add(
          new NewTransaction.Line(
              line.path("accountName").asText(),
              normalizeAmount(line.path("accountAmount").decimalValue()),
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
    write("transactions", "delete", String.valueOf(transactionId));
  }

  /** The only commands allowed to write; every other one runs with the read-only guard. */
  static boolean isWrite(List<String> command) {
    return command.size() > 2 && WRITES.contains(command.get(1) + " " + command.get(2));
  }

  /** Names the vault, so that what is changed is what was copied. */
  private JsonNode write(String... arguments) {
    return callVault(vault().toString(), arguments);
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
    Optional<Map<String, String>> all = allDetails();
    if (all.isPresent()) return all.get().get(lineItemId);
    JsonNode sources = call("line-items", "source", lineItemId);
    for (JsonNode source : sources) {
      String details = source.path("details").asText(null);
      if (details != null && !details.isBlank()) return details;
    }
    return null;
  }

  /**
   * One read-only query on the vault's database, as the CLI only gives the description of one line
   * per call, and there are more than a thousand to read.
   */
  private synchronized Optional<Map<String, String>> allDetails() {
    if (allDetails != null) return allDetails;
    try {
      String database = vault().resolve("StoreContent/core.sql").toString();
      String json = runner.run(List.of(SQLITE, "-readonly", "-json", database, ALL_DETAILS));
      Map<String, String> details = new HashMap<>();
      // sqlite3 prints nothing at all when there are no rows
      if (!json.isBlank()) {
        for (JsonNode row : objectMapper.readTree(json)) {
          details.putIfAbsent(row.path("line").asText(), row.path("details").asText());
        }
      }
      allDetails = Optional.of(details);
    } catch (IOException | BanktivityException e) {
      logger.info("Reading the bank descriptions one by one, which is slower: {}", e.getMessage());
      allDetails = Optional.empty();
    }
    return allDetails;
  }

  private JsonNode call(String... arguments) {
    return callVault(vaultPath, arguments);
  }

  private JsonNode callVault(String vault, String... arguments) {
    List<String> command = new ArrayList<>();
    command.add(cliPath);
    command.addAll(List.of(arguments));
    if (vault != null) {
      command.add("--vault");
      command.add(vault);
    }
    command.add("--format");
    command.add("compact");
    try {
      return objectMapper.readTree(runner.run(command));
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

  private static String runProcess(List<String> command) throws IOException {
    ProcessBuilder builder = new ProcessBuilder(command);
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
        throw new IOException("exit code " + process.exitValue() + ": " + stderr);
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
