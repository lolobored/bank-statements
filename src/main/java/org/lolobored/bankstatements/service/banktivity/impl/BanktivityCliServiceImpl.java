package org.lolobored.bankstatements.service.banktivity.impl;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.lolobored.bankstatements.model.BanktivityEntry;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Reads Banktivity through banktivity-cli (github.com/david00769/banktivity-swift-mcp). Every call
 * runs with BANKTIVITY_STORE_READ_ONLY=1, so this service can never change the vault.
 */
@Service
public class BanktivityCliServiceImpl implements BanktivityService {

  static final String DEFAULT_CLI_NAME = "banktivity-cli";
  private static final long TIMEOUT_SECONDS = 60;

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
      String note = noteOf(transaction);
      for (JsonNode line : transaction.path("lineItems")) {
        if (!accountName.equals(line.path("accountName").asText())) continue;
        BigDecimal amount = normalizeAmount(line.path("accountAmount").decimalValue());
        // a transaction this app created keeps the bank's description in its note
        String rawDetails =
            note != null
                ? note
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
        lines.add(
            new BanktivityLine(
                date,
                normalizeAmount(line.path("accountAmount").decimalValue()),
                title,
                List.copyOf(others),
                noteOf(transaction) != null
                    ? noteOf(transaction)
                    : rawDetails(line.path("id").asText())));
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
              c.path("uniqueId").asText()));
    }
    return categories;
  }

  private static String noteOf(JsonNode transaction) {
    String note = transaction.path("note").asText(null);
    return note != null && !note.isBlank() ? note : null;
  }

  /** The bank's original description for a line item, or null for a manual entry. */
  private String rawDetails(String lineItemId) {
    JsonNode sources = call("line-items", "source", lineItemId);
    for (JsonNode source : sources) {
      String details = source.path("details").asText(null);
      if (details != null && !details.isBlank()) return details;
    }
    return null;
  }

  private JsonNode call(String... arguments) {
    List<String> command = new ArrayList<>();
    command.add(cliPath);
    command.addAll(List.of(arguments));
    if (vaultPath != null) {
      command.add("--vault");
      command.add(vaultPath);
    }
    command.add("--format");
    command.add("compact");
    try {
      return objectMapper.readTree(runner.run(command));
    } catch (IOException e) {
      throw new BanktivityException(
          "banktivity-cli failed (" + String.join(" ", arguments) + "): " + e.getMessage(), e);
    }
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
    builder.environment().put("BANKTIVITY_STORE_READ_ONLY", "1");
    File stderrFile = File.createTempFile("banktivity-cli", ".err");
    builder.redirectError(stderrFile);
    try {
      Process process = builder.start();
      String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        throw new IOException("timed out after " + TIMEOUT_SECONDS + "s");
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
