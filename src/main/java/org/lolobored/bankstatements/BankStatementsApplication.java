package org.lolobored.bankstatements;

import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.IdentityHashMap;
import java.util.concurrent.*;
import java.util.stream.Collectors;
import org.apache.commons.io.FileUtils;
import org.lolobored.bankstatements.model.Statement;
import org.lolobored.bankstatements.model.Transaction;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.config.Account;
import org.lolobored.bankstatements.model.config.Bank;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.bitwarden.BitwardenService;
import org.lolobored.bankstatements.service.config.ConfigValidationService;
import org.lolobored.bankstatements.service.dedup.DedupReport;
import org.lolobored.bankstatements.service.dedup.TransactionDeduplicationService;
import org.lolobored.bankstatements.service.directimport.DirectImporter;
import org.lolobored.bankstatements.service.filter.StatementsFilterService;
import org.lolobored.bankstatements.service.investment.HoldingsComparison;
import org.lolobored.bankstatements.service.investment.InvestmentPlanner;
import org.lolobored.bankstatements.service.investment.WealthDownload;
import org.lolobored.bankstatements.service.rules.CategorizationService;
import org.lolobored.bankstatements.service.rules.Categorizer;
import org.lolobored.bankstatements.service.rules.ImportPlan;
import org.lolobored.bankstatements.service.rules.RulesReportService;
import org.lolobored.bankstatements.service.rules.ScheduleMatcher;
import org.lolobored.bankstatements.service.rules.TransferPairer;
import org.lolobored.bankstatements.service.scrapers.*;
import org.lolobored.bankstatements.utils.ChromeUserAgent;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.firefox.FirefoxProfile;
import org.openqa.selenium.safari.SafariDriver;
import org.openqa.selenium.safari.SafariOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BankStatementsApplication implements ApplicationRunner {

  @Autowired private TransactionDeduplicationService transactionDeduplicationService;
  @Autowired private BanktivityService banktivityService;
  @Autowired private ConfigValidationService configValidationService;
  @Autowired private RulesReportService rulesReportService;
  @Autowired private CategorizationService categorizationService;
  @Autowired private DirectImporter directImporter;
  @Autowired private MetroService metroService;
  @Autowired private AmexService amexService;
  @Autowired private CreditMutService creditMutService;
  @Autowired private RevolutService revolutService;
  @Autowired private CommBankService commBankService;
  @Autowired private WestpacService westpacService;
  @Autowired private UOBService uobService;
  @Autowired private OCBCService ocbcService;
  @Autowired private BitwardenService bitwardenService;
  @Autowired private StatementsFilterService statementsFilterService;

  private static final String METRO = "metro";
  private static final String CREDIT_MUT = "credit mutuel";
  private static final String AMEX = "amex";
  private static final String REVOLUT = "revolut";
  private static final String COMM_BANK = "comm bank";
  private static final String WESTPAC = "westpac";
  private static final String UOB = "uob";
  private static final String OCBC = "ocbc";
  static final Set<String> SUPPORTED_BANKS =
      Set.of(METRO, CREDIT_MUT, AMEX, REVOLUT, COMM_BANK, WESTPAC, UOB, OCBC);

  // Banks whose bot protection (OCBC: Akamai Bot Manager) answers headless/automated browsers
  // with an "Access Denied" page. With Chrome they run headless with the automation markers hidden
  // and a regular (non-"HeadlessChrome") user-agent; when the installed Chrome version can't be
  // read to build that user-agent, or with Firefox, they run in a visible window instead.
  private static final Set<String> BOT_PROTECTED_BANKS = Set.of(OCBC);

  private static final int CHROME_BROWSER = 0;
  private static final int FIREFOX_BROWSER = 1;
  private static final int SAFARI_BROWSER = 2;

  private final Logger logger = LoggerFactory.getLogger(BankStatementsApplication.class);
  private final Set<WebDriver> activeDrivers = ConcurrentHashMap.newKeySet();

  public static void main(String[] args) {
    var ctx = SpringApplication.run(BankStatementsApplication.class, args);
    var app = ctx.getBean(BankStatementsApplication.class);
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              for (WebDriver driver : app.activeDrivers) {
                try {
                  driver.quit();
                } catch (Exception ignored) {
                }
              }
            }));
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    if (args.containsOption("rules-report")) {
      runRulesReport(args);
      return;
    }
    if (args.containsOption("undo-import")) {
      if (!args.containsOption("json") && !args.containsOption("import-backups")) {
        logger.error("--undo-import needs --json or --import-backups to find the last import");
        System.exit(-1);
      }
      banktivityService.configure(
          args.containsOption("banktivity-cli")
              ? args.getOptionValues("banktivity-cli").get(0)
              : null,
          args.containsOption("banktivity-vault")
              ? args.getOptionValues("banktivity-vault").get(0)
              : null);
      directImporter.undoLast(importDirectory(args)).forEach(logger::info);
      return;
    }
    boolean dryRun = args.containsOption("import-plan");
    boolean succeeded = true;
    Path downloads = Files.createTempDirectory("statements");
    Map<String, String> accountReplacements = new HashMap<>();
    Map<String, String> accountCurrencies = new HashMap<>();
    Map<String, Account> accountSettings = new HashMap<>();
    LocalDate startingDate = LocalDate.parse("1970-01-01");

    if (!args.containsOption("json")) {
      logger.error(
          "Option --json is mandatory and should contain the json config file path for the banks");
      System.exit(-1);
    }

    if (args.containsOption("monthly")) {
      LocalDate comparableDate = LocalDate.now().withDayOfMonth(1);
      if (comparableDate.isAfter(startingDate)) startingDate = comparableDate;
    }
    if (args.containsOption("days")) {
      LocalDate comparableDate =
          LocalDate.now().minusDays(Integer.parseInt(args.getOptionValues("days").get(0)));
      if (comparableDate.isAfter(startingDate)) startingDate = comparableDate;
    }
    if (args.containsOption("month")) {
      LocalDate comparableDate = LocalDate.now().minusDays(30);
      if (comparableDate.isAfter(startingDate)) startingDate = comparableDate;
    }
    if (args.containsOption("date")) {
      logger.info("Initial date [" + args.getOptionValues("date").get(0) + "]");
      try {
        LocalDate comparableDate = LocalDate.parse(args.getOptionValues("date").get(0));
        if (comparableDate.isAfter(startingDate)) startingDate = comparableDate;
      } catch (Exception err) {
        logger.error("Date parameter is supposed to be using the format yyyy-MM-dd");
        System.exit(-1);
      }
    }

    File screenshotsDirectory =
        args.containsOption("screenshots")
            ? new File(args.getOptionValues("screenshots").get(0))
            : new File(System.getProperty("user.home"), "Downloads");
    String jsonFilePath = args.getOptionValues("json").get(0);
    logger.info("JSON file [" + new File(jsonFilePath).getAbsolutePath() + "]");
    if (!new File(jsonFilePath).exists()) {
      logger.error("JSON file does not exists at [" + jsonFilePath + "]");
      System.exit(-1);
    }

    boolean headed = args.containsOption("headed");

    int browserType = CHROME_BROWSER;
    if (args.getOptionValues("browser") != null) {
      switch (args.getOptionValues("browser").get(0).toLowerCase().trim()) {
        case "firefox":
          browserType = FIREFOX_BROWSER;
          break;
        case "safari":
          browserType = SAFARI_BROWSER;
          break;
        case "chrome":
        case "":
          browserType = CHROME_BROWSER;
          break;
        default:
          throw new Exception(
              args.getOptionValues("browser").get(0).trim()
                  + " is not part of the supported browser");
      }
    }

    // Driver binaries are resolved by Selenium Manager on each driver creation, matching the
    // installed browser version (WebDriverManager cached a stale Chrome version after updates)
    try {
      ObjectMapper objectMapper = configObjectMapper();
      List<Bank> banks =
          objectMapper.readValue(
              Files.readString(Path.of(jsonFilePath)), new TypeReference<List<Bank>>() {});

      // Collect per-account config from all accounts (including disabled banks)
      for (Bank bank : banks) {
        for (Account account : bank.getAccounts()) {
          if (account.getBanktivitySuffix() != null) {
            accountReplacements.put(account.getAccountId(), account.getBanktivitySuffix());
          }
          if (account.getCurrency() != null) {
            accountCurrencies.put(account.getAccountId(), account.getCurrency());
          }
          // Build the same key that StatementsFilterServiceImpl produces
          String settingsKey = account.getAccountId();
          if (account.getBanktivitySuffix() != null)
            settingsKey += "-" + account.getBanktivitySuffix();
          accountSettings.put(settingsKey, account);
        }
      }

      banktivityService.configure(
          args.containsOption("banktivity-cli")
              ? args.getOptionValues("banktivity-cli").get(0)
              : null,
          args.containsOption("banktivity-vault")
              ? args.getOptionValues("banktivity-vault").get(0)
              : null);
      // Stop before any browser opens or MFA prompt is sent if the config can't work
      List<String> configProblems = configValidationService.validate(banks, SUPPORTED_BANKS);
      if (!configProblems.isEmpty()) {
        logger.error("╔══════════════════════════════════════╗");
        logger.error("║  CONFIGURATION PROBLEMS — NOT RUN    ║");
        logger.error("╚══════════════════════════════════════╝");
        logger.error("In [{}]:", new File(jsonFilePath).getAbsolutePath());
        configProblems.forEach(p -> logger.error("  - {}", p));
        System.exit(-1);
      }

      Optional<String> notReady = dryRun ? Optional.empty() : directImporter.whyNotReady();
      if (notReady.isPresent()) {
        logger.error("Not run, nothing was downloaded: {}", notReady.get());
        System.exit(1);
      }

      boolean anyBankUsesBitwarden =
          banks.stream()
              .anyMatch(
                  b -> b.getBitwardenItemName() != null && !b.getBitwardenItemName().isEmpty());
      if (anyBankUsesBitwarden) {
        bitwardenService.checkVaultAccess();
      }
      for (Bank bank : banks) {
        bitwardenService.resolveCredentials(bank);
      }

      String regularUserAgent = null;
      if (browserType == CHROME_BROWSER
          && !headed
          && banks.stream().anyMatch(b -> b.isEnabled() && isBotProtected(b.getName()))) {
        regularUserAgent = ChromeUserAgent.detect().orElse(null);
        if (regularUserAgent == null) {
          logger.warn(
              "Could not read the installed Chrome version: bot-protected banks will run in a"
                  + " visible window");
        }
      }

      // Build one task per enabled bank — each gets its own WebDriver and download subdirectory
      final int finalBrowserType = browserType;
      final boolean finalHeaded = headed;
      final String finalUserAgent = regularUserAgent;
      final File finalScreenshotsDirectory = screenshotsDirectory;
      List<Callable<List<Statement>>> tasks = new ArrayList<>();
      List<String> taskBankNames = new ArrayList<>();

      for (Bank bank : banks) {
        if (!bank.isEnabled()) {
          logger.info("Skipping disabled bank [{}]", bank.getName());
          continue;
        }
        BankGenericService service = resolveService(bank.getName());
        if (service == null) continue;

        Path bankDownloadDir = downloads.resolve(bank.getName().replaceAll("\\s+", "-"));
        Files.createDirectories(bankDownloadDir);

        taskBankNames.add(bank.getName());
        tasks.add(() -> {
          WebDriver driver =
              createWebDriver(
                  finalBrowserType,
                  bankDownloadDir,
                  finalHeaded,
                  isBotProtected(bank.getName()),
                  finalUserAgent);
          activeDrivers.add(driver);
          try {
            return service.downloadStatements(driver, bank, bankDownloadDir.toString());
          } catch (Exception e) {
            saveErrorScreenshot(driver, bank.getName(), finalScreenshotsDirectory);
            throw e;
          } finally {
            activeDrivers.remove(driver);
            driver.quit();
          }
        });
      }

      // Run all banks in parallel
      ExecutorService executor = Executors.newCachedThreadPool();
      List<Future<List<Statement>>> futures;
      try {
        futures = executor.invokeAll(tasks);
      } finally {
        executor.shutdown();
      }

      // Collect results — keep going even if some banks fail
      List<Statement> statements = new ArrayList<>();
      List<String> failures = new ArrayList<>();
      for (int i = 0; i < futures.size(); i++) {
        String bankName = taskBankNames.get(i);
        try {
          statements.addAll(futures.get(i).get());
        } catch (ExecutionException e) {
          Throwable cause = e.getCause();
          String msg =
              cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
          failures.add(bankName + ": " + msg);
          logger.error("Bank [{}] failed", bankName, cause);
        }
      }
      if (!failures.isEmpty()) {
        logger.error("╔══════════════════════════════════════╗");
        logger.error("║         BANK SCRAPING FAILURES       ║");
        logger.error("╠══════════════════════════════════════╣");
        failures.forEach(f -> logger.error("║  ✗ {}", f));
        logger.error("╚══════════════════════════════════════╝");
      }
      if (statements.isEmpty() && !failures.isEmpty()) {
        throw new RuntimeException("All banks failed — no statements to process");
      }

      // Apply per-account currency overrides before filtering (filtering may modify account
      // numbers)
      statements.forEach(s -> {
        String currency = accountCurrencies.get(s.getAccountNumber());
        if (currency != null) s.setCurrency(currency);
      });

      // by Banktivity account; the steps below only keep the transactions
      Map<String, WealthDownload> wealth = new LinkedHashMap<>();
      Map<String, Map<String, String>> funds = new HashMap<>();
      for (Statement s : statements) {
        if (s.getWealth() == null) continue;
        Account account = investmentAccount(banks, s.getAccountNumber());
        wealth.put(account.getBanktivityAccount(), s.getWealth());
        funds.put(account.getBanktivityAccount(), account.getFunds());
      }

      statements =
          statementsFilterService.filterStatements(statements, startingDate, accountReplacements);

      statements = onlyConfigured(statements, accountSettings);
      DedupReport dedupReport = new DedupReport();
      statements =
          transactionDeduplicationService.dropKnown(statements, accountSettings, dedupReport);
      if (args.containsOption("dedup-report")) {
        writeReport(args, "dedup-report", dedupReport.toMarkdown());
      }

      ImportPlan plan =
          importPlan(
              args,
              statements,
              accountSettings,
              unreadableAccounts(dedupReport),
              cashAccounts(banks));
      wealth.forEach((account, download) ->
          download
              .rows()
              .toReport()
              .forEach(skipped -> {
                String note = skipped.reason() + ": " + skipped.row();
                plan.note("Not created, to check by hand: " + account, note);
                logger.warn("Not created in [{}]: {}", account, note);
              }));
      enabledAccounts(banks).stream()
          .filter(a -> !plan.getItemsByAccount().containsKey(a))
          .forEach(plan::notDownloaded);
      if (dryRun) {
        compareHoldings(wealth, funds)
            .forEach((account, differences) ->
                differences.forEach(d ->
                    plan.note(
                        "OCBC's holdings and Banktivity, before this import: " + account, d)));
        writeReport(args, "import-plan", plan.toMarkdown());
        logger.info("Dry run: nothing was written to Banktivity");
      } else {
        succeeded =
            importIntoBanktivity(plan, accountSettings, dedupReport, importDirectory(args))
                && unreadableAccounts(dedupReport).isEmpty();
        compareHoldings(wealth, funds);
      }
    } finally {
      FileUtils.deleteDirectory(downloads.toFile());
    }
    if (!succeeded) System.exit(1);
  }

  private static Account investmentAccount(List<Bank> banks, String accountNumber) {
    return banks.stream()
        .filter(Bank::isEnabled)
        .flatMap(b -> b.getAccounts().stream())
        .filter(a -> Account.INVESTMENT.equals(a.getType()))
        .filter(a -> accountNumber.equals(a.getAccountId()))
        .findFirst()
        .orElseThrow();
  }

  /**
   * By investment account, the account its cash most likely comes from: the only debit account of
   * the same bank. Both are names in Banktivity.
   */
  static Map<String, String> cashAccounts(List<Bank> banks) {
    Map<String, String> cashAccounts = new HashMap<>();
    for (Bank bank : banks) {
      if (!bank.isEnabled() || bank.getAccounts() == null) continue;
      List<String> debit =
          bank.getAccounts().stream()
              .filter(a -> Account.DEBIT.equals(a.getType()))
              .map(Account::getBanktivityAccount)
              .toList();
      if (debit.size() != 1) continue;
      bank.getAccounts().stream()
          .filter(a -> Account.INVESTMENT.equals(a.getType()))
          .forEach(a -> cashAccounts.put(a.getBanktivityAccount(), debit.get(0)));
    }
    return cashAccounts;
  }

  /** The differences by Banktivity account, which are logged too. */
  private Map<String, List<String>> compareHoldings(
      Map<String, WealthDownload> wealth, Map<String, Map<String, String>> funds) {
    Map<String, List<String>> result = new LinkedHashMap<>();
    wealth.forEach((account, download) -> {
      List<String> differences;
      try {
        differences =
            HoldingsComparison.differences(
                download, banktivityService.position(account), funds.get(account));
      } catch (BanktivityException e) {
        differences = List.of("Could not be compared: " + e.getMessage());
      }
      if (differences.isEmpty()) logger.info("[{}] agrees with OCBC's holdings", account);
      differences.forEach(d -> logger.warn("[{}] differs from OCBC's holdings: {}", account, d));
      result.put(account, differences);
    });
    return result;
  }

  private void writeReport(ApplicationArguments args, String option, String content)
      throws IOException {
    File file = new File(args.getOptionValues(option).get(0));
    if (file.getParentFile() != null) file.getParentFile().mkdirs();
    FileUtils.writeStringToFile(file, content, Charset.defaultCharset());
    logger.info("Report written to [{}]", file.getAbsolutePath());
  }

  /** Some banks deliver every account they find, listed in the config or not. */
  private List<Statement> onlyConfigured(
      List<Statement> statements, Map<String, Account> accountSettings) {
    List<Statement> configured = new ArrayList<>();
    for (Statement statement : statements) {
      Account account = accountSettings.get(statement.getAccountNumber());
      if (account != null && account.getBanktivityAccount() != null) {
        configured.add(statement);
      } else {
        logger.warn(
            "Account [{}] is not imported: add it to the config with its banktivityAccount",
            statement.getAccountNumber());
      }
    }
    return configured;
  }

  /** Accounts whose duplicates couldn't be checked: importing directly could double them. */
  private static Set<String> unreadableAccounts(DedupReport report) {
    return report.getSections().stream()
        .filter(s -> s.getMode() == DedupReport.Mode.BANKTIVITY_UNREADABLE)
        .map(DedupReport.AccountSection::getAccountNumber)
        .collect(Collectors.toSet());
  }

  /** Where an import copies the vault: next to the config unless set. */
  private static Path importDirectory(ApplicationArguments args) {
    if (args.containsOption("import-backups")) {
      return Path.of(args.getOptionValues("import-backups").get(0)).toAbsolutePath();
    }
    return Path.of(args.getOptionValues("json").get(0))
        .toAbsolutePath()
        .resolveSibling("banktivity-imports");
  }

  /** By identity: two purchases can be equal. */
  static Map<Transaction, String> possibleDuplicates(DedupReport report) {
    Map<Transaction, String> warnings = new IdentityHashMap<>();
    report.getSections().stream()
        .flatMap(s -> s.getCreated().stream())
        .filter(r -> r.warning() != null)
        .filter(r -> !r.warning().endsWith(DedupReport.MATCHED_ELSEWHERE))
        .forEach(r -> warnings.put(r.tx(), r.warning()));
    return warnings;
  }

  /** Creates the plan's transactions in Banktivity, and returns whether all went well. */
  private boolean importIntoBanktivity(
      ImportPlan plan,
      Map<String, Account> accountSettings,
      DedupReport dedupReport,
      Path directory) {
    if (!plan.getErrors().isEmpty()) {
      logger.error("Nothing was imported. Run again once this is fixed: nothing is lost");
      return false;
    }
    Map<String, Integer> dateTolerance = new HashMap<>();
    accountSettings.values().stream()
        .filter(a -> a.getBanktivityAccount() != null)
        .forEach(a ->
            dateTolerance.put(
                a.getBanktivityAccount(),
                // found again by its exact date only, so a transfer has to keep that one
                Account.INVESTMENT.equals(a.getType())
                    ? Integer.valueOf(0)
                    : a.getDateTolerance() != null
                        ? a.getDateTolerance()
                        : TransactionDeduplicationService.DEFAULT_DATE_TOLERANCE));
    Map<Transaction, String> warnings = possibleDuplicates(dedupReport);

    DirectImporter.Result result =
        directImporter.run(plan, dateTolerance, warnings, directory, LocalDate.now());
    logger.info("Created in Banktivity: {}", result.created());
    if (result.alreadyThere() > 0) {
      logger.info("Transfers already there from the other account: {}", result.alreadyThere());
    }
    if (result.waiting() > 0) {
      logger.info("Recent transfers left for a later run: {}", result.waiting());
    }
    result.toCheck().forEach(c -> logger.info("To check: {}", c));
    result.failed().forEach(f -> logger.error("Not created: {}", f));
    if (result.error() != null) logger.error("The import stopped: {}", result.error());
    if (result.error() == null && result.failed().isEmpty()) return true;
    logger.error("What wasn't created is tried again on the next run");
    return false;
  }

  /**
   * What an import creates: for every account Banktivity could be read for, the transactions left
   * after duplicate detection with the payee and category they get. Nothing is written to
   * Banktivity here. If it can't be read, the plan only holds errors.
   */
  private ImportPlan importPlan(
      ApplicationArguments args,
      List<Statement> statements,
      Map<String, Account> accountSettings,
      Set<String> excludedAccounts,
      Map<String, String> cashAccounts) {
    Map<Statement, String> banktivityAccountOf = new LinkedHashMap<>();
    for (Statement statement : statements) {
      Account account = accountSettings.get(statement.getAccountNumber());
      if (!excludedAccounts.contains(statement.getAccountNumber())) {
        banktivityAccountOf.put(statement, account.getBanktivityAccount());
      }
    }
    ImportPlan plan = new ImportPlan();
    if (banktivityAccountOf.isEmpty()) {
      logger.warn("Nothing to import");
    } else {
      LocalDate since = rulesSince(args);
      try {
        Categorizer categorizer =
            categorizationService.load(
                banktivityAccountOf.values().stream().distinct().toList(), since);
        Map<String, List<BanktivityLine>> existing = new LinkedHashMap<>();
        Set<String> realAccounts = banktivityService.accountNames();
        LocalDate earliest =
            banktivityAccountOf.keySet().stream()
                .flatMap(s -> s.getTransactions().stream())
                .map(Transaction::getDate)
                .min(Comparator.naturalOrder())
                .orElse(null);
        if (earliest != null) {
          LocalDate from = earliest.minusDays(TransferPairer.MAX_DAYS_APART);
          for (String account : new LinkedHashSet<>(banktivityAccountOf.values())) {
            existing.put(account, banktivityService.lines(account, from));
          }
        }
        banktivityAccountOf.forEach((statement, banktivityAccount) -> {
          plan.account(banktivityAccount, statement.getCurrency());
          statement
              .getTransactions()
              .forEach(tx -> {
                if (tx.getInvestment() != null) {
                  InvestmentPlanner.add(
                      plan, banktivityAccount, tx, cashAccounts.get(banktivityAccount));
                } else {
                  plan.add(banktivityAccount, tx, categorizer.suggest(tx.getLabel()));
                }
              });
        });
        ScheduleMatcher.match(
            plan,
            banktivityService.scheduledTransactions(),
            banktivityService.templates(),
            banktivityService.categories());
        TransferPairer.pair(plan, existing, realAccounts);
      } catch (BanktivityException e) {
        logger.error("Could not prepare the import plan: {}", e.getMessage());
        banktivityAccountOf.values().forEach(a -> plan.error(a, e.getMessage()));
      }
    }
    return plan;
  }

  /** The Banktivity accounts of the enabled banks. */
  static List<String> enabledAccounts(List<Bank> banks) {
    return banks.stream()
        .filter(Bank::isEnabled)
        .filter(b -> b.getAccounts() != null)
        .flatMap(b -> b.getAccounts().stream())
        .map(Account::getBanktivityAccount)
        .filter(a -> a != null && !a.isBlank())
        .distinct()
        .toList();
  }

  private static LocalDate rulesSince(ApplicationArguments args) {
    return args.containsOption("rules-since")
        ? LocalDate.parse(args.getOptionValues("rules-since").get(0))
        : LocalDate.now().minusMonths(6);
  }

  /**
   * Read-only: compares Banktivity's import rules with what was kept on the imported transactions
   * of every enabled account that sets banktivityAccount, and writes the suggestions. Nothing is
   * scraped.
   */
  private void runRulesReport(ApplicationArguments args) throws IOException {
    if (!args.containsOption("json")) {
      logger.error("Option --json is mandatory: the accounts to analyse come from it");
      System.exit(-1);
    }
    String jsonFilePath = args.getOptionValues("json").get(0);
    List<Bank> banks =
        configObjectMapper()
            .readValue(Files.readString(Path.of(jsonFilePath)), new TypeReference<List<Bank>>() {});
    List<String> accounts = enabledAccounts(banks);
    if (accounts.isEmpty()) {
      logger.error(
          "No enabled account in [{}] sets \"banktivityAccount\": nothing to analyse",
          jsonFilePath);
      System.exit(-1);
    }
    banktivityService.configure(
        args.containsOption("banktivity-cli")
            ? args.getOptionValues("banktivity-cli").get(0)
            : null,
        args.containsOption("banktivity-vault")
            ? args.getOptionValues("banktivity-vault").get(0)
            : null);
    LocalDate since = rulesSince(args);
    logger.info("Analysing import rules on {} since {}", accounts, since);
    File reportFile = new File(args.getOptionValues("rules-report").get(0));
    if (reportFile.getParentFile() != null) reportFile.getParentFile().mkdirs();
    FileUtils.writeStringToFile(
        reportFile,
        rulesReportService.build(accounts, since).toMarkdown(),
        Charset.defaultCharset());
    logger.info("Rules report written to [{}]", reportFile.getAbsolutePath());
  }

  /**
   * Reads banks.json allowing // and block comments and trailing commas, to comment out entries.
   */
  static ObjectMapper configObjectMapper() {
    return JsonMapper.builder()
        .enable(JsonReadFeature.ALLOW_JAVA_COMMENTS)
        .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
        .build();
  }

  private BankGenericService resolveService(String bankName) {
    return switch (bankName) {
      case METRO -> metroService;
      case CREDIT_MUT -> creditMutService;
      case AMEX -> amexService;
      case REVOLUT -> revolutService;
      case COMM_BANK -> commBankService;
      case WESTPAC -> westpacService;
      case UOB -> uobService;
      case OCBC -> ocbcService;
      default -> null;
    };
  }

  static boolean isBotProtected(String bankName) {
    return BOT_PROTECTED_BANKS.contains(bankName);
  }

  /**
   * Bot-protected banks only run headless when a regular user-agent is available to replace the
   * "HeadlessChrome" one.
   */
  static boolean runsHeadless(boolean headed, boolean botProtected, String regularUserAgent) {
    return !headed && (!botProtected || regularUserAgent != null);
  }

  static ChromeOptions chromeOptions(
      Path downloadDir, boolean headed, boolean botProtected, String regularUserAgent) {
    ChromeOptions opts = new ChromeOptions();
    opts.addArguments("--window-size=1920,1080", "--disable-popup-blocking");
    boolean headless = runsHeadless(headed, botProtected, regularUserAgent);
    if (headless) {
      opts.addArguments("--headless=new");
    }
    if (botProtected) {
      // No navigator.webdriver flag / "controlled by automated software" switch
      opts.addArguments("--disable-blink-features=AutomationControlled");
      opts.setExperimentalOption("excludeSwitches", List.of("enable-automation"));
      if (headless) {
        opts.addArguments("--user-agent=" + regularUserAgent);
      }
    }
    Map<String, Object> prefs = new HashMap<>();
    prefs.put("profile.default_content_settings.popups", 0);
    prefs.put("download.default_directory", downloadDir.toAbsolutePath().toString());
    opts.setExperimentalOption("prefs", prefs);
    return opts;
  }

  private WebDriver createWebDriver(
      int browserType,
      Path downloadDir,
      boolean headed,
      boolean botProtected,
      String regularUserAgent) {
    switch (browserType) {
      case CHROME_BROWSER:
        {
          return new ChromeDriver(
              chromeOptions(downloadDir, headed, botProtected, regularUserAgent));
        }
      case FIREFOX_BROWSER:
        {
          FirefoxProfile profile = new FirefoxProfile();
          profile.setPreference("browser.download.folderList", 2);
          profile.setPreference("browser.download.manager.showWhenStarting", false);
          profile.setPreference("browser.download.dir", downloadDir.toAbsolutePath().toString());
          profile.setPreference("browser.helperApps.neverAsk.saveToDisk", "application/x-gzip");
          FirefoxOptions opts = new FirefoxOptions();
          if (!headed && !botProtected) {
            opts.addArguments("--headless");
          }
          opts.setProfile(profile);
          return new FirefoxDriver(opts);
        }
      default:
        return new SafariDriver(new SafariOptions());
    }
  }

  private void saveErrorScreenshot(WebDriver driver, String bankName, File screenshotsDir) {
    try {
      File screenshot = ((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE);
      String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
      File dest = new File(screenshotsDir, "error-" + bankName + "-" + timestamp + ".png");
      FileUtils.copyFile(screenshot, dest);
      logger.error("Screenshot for [{}] saved to: {}", bankName, dest.getAbsolutePath());
    } catch (Exception e) {
      logger.warn("Could not take error screenshot for [{}]: {}", bankName, e.getMessage());
    }
  }
}
