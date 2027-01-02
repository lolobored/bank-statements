package org.lolobored.banktivitysync;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.IdentityHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.bitwarden.BitwardenService;
import org.lolobored.banktivitysync.service.browser.BrowserFactory;
import org.lolobored.banktivitysync.service.browser.BrowserFactory.Browser;
import org.lolobored.banktivitysync.service.browser.BrowserProfile;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigException;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.directimport.DirectImporter;
import org.lolobored.banktivitysync.service.filter.StatementsFilterService;
import org.lolobored.banktivitysync.service.investment.HoldingsComparison;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentPlanner;
import org.lolobored.banktivitysync.service.otp.MessagesOtpReader;
import org.lolobored.banktivitysync.service.otp.OtpGate;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.PendingPrices;
import org.lolobored.banktivitysync.service.prices.PriceSyncService;
import org.lolobored.banktivitysync.service.rules.CategorizationService;
import org.lolobored.banktivitysync.service.rules.Categorizer;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.lolobored.banktivitysync.service.rules.RulesReportService;
import org.lolobored.banktivitysync.service.rules.ScheduleMatcher;
import org.lolobored.banktivitysync.service.rules.TransferPairer;
import org.lolobored.banktivitysync.service.scrapers.*;
import org.lolobored.banktivitysync.service.sites.Only;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteRunner;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.service.sites.prices.GreatEasternService;
import org.lolobored.banktivitysync.service.sites.prices.RoyalLondonService;
import org.lolobored.banktivitysync.service.sites.prices.YahooService;
import org.lolobored.banktivitysync.utils.ChromeUserAgent;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class BanktivitySyncApplication implements ApplicationRunner {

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
  @Autowired private YahooService yahooService;
  @Autowired private GreatEasternService greatEasternService;
  @Autowired private RoyalLondonService royalLondonService;
  @Autowired private OtpGate otpGate;
  @Autowired private BanktivityWriter banktivityWriter;
  @Autowired private BitwardenService bitwardenService;
  @Autowired private StatementsFilterService statementsFilterService;
  @Autowired private OpenBrowsers openBrowsers;

  private static final Duration OTP_TIMEOUT = Duration.ofSeconds(180);
  private static final Duration OTP_POLL_INTERVAL = Duration.ofSeconds(2);

  private final Logger logger = LoggerFactory.getLogger(BanktivitySyncApplication.class);

  public static void main(String[] args) {
    SpringApplication.run(BanktivitySyncApplication.class, args);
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
    LocalDate startingDate = LocalDate.parse("1970-01-01");

    if (!args.containsOption("json")) {
      logger.error(
          "Option --json is mandatory and should contain the json config file path for the sites");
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

    Browser browser = Browser.CHROME;
    if (args.getOptionValues("browser") != null) {
      switch (args.getOptionValues("browser").get(0).toLowerCase().trim()) {
        case "firefox":
          browser = Browser.FIREFOX;
          break;
        case "safari":
          browser = Browser.SAFARI;
          break;
        case "chrome":
        case "":
          browser = Browser.CHROME;
          break;
        default:
          throw new Exception(
              args.getOptionValues("browser").get(0).trim()
                  + " is not part of the supported browser");
      }
    }

    if (args.containsOption("otp-file")) {
      otpGate.setFileMode(true);
      logger.info("OTP mode: file-based (/tmp/<site>-otp.txt)");
    }
    if (args.containsOption("otp-messages")) {
      otpGate.setMessagesMode(
          new MessagesOtpReader(MessagesOtpReader.DEFAULT_DB), OTP_TIMEOUT, OTP_POLL_INTERVAL);
    }

    try {
      List<Site> sites = readConfig(jsonFilePath);
      Map<String, Account> accountSettings = accountSettings(sites);

      banktivityService.configure(
          args.containsOption("banktivity-cli")
              ? args.getOptionValues("banktivity-cli").get(0)
              : null,
          args.containsOption("banktivity-vault")
              ? args.getOptionValues("banktivity-vault").get(0)
              : null);
      // Stop before any browser opens or MFA prompt is sent if the config can't work
      List<String> configProblems = configValidationService.validate(sites);
      if (!configProblems.isEmpty()) {
        refuse(jsonFilePath, configProblems);
      }

      Optional<String> notReady = dryRun ? Optional.empty() : directImporter.whyNotReady();
      if (notReady.isPresent()) {
        logger.error("Not run, nothing was downloaded: {}", notReady.get());
        System.exit(1);
      }

      Map<KnownSite, SiteService> services = siteServices();
      sites.stream()
          .filter(site -> Wanted.of(site, Only.EVERYTHING).nothing())
          .forEach(
              site -> logger.warn("Site [{}] has nothing to download: skipped", site.getName()));
      List<Site> opened = sitesToOpen(sites);

      if (opened.stream().anyMatch(site -> StringUtils.isNotEmpty(site.getBitwarden()))) {
        bitwardenService.checkVaultAccess();
      }
      for (Site site : opened) {
        bitwardenService.resolveCredentials(site);
      }

      String regularUserAgent = null;
      if (browser == Browser.CHROME
          && !headed
          && opened.stream()
              .anyMatch(site -> knownSite(site).profile() == BrowserProfile.BOT_PROTECTED)) {
        regularUserAgent = ChromeUserAgent.detect().orElse(null);
        if (regularUserAgent == null) {
          logger.warn(
              "Could not read the installed Chrome version: bot-protected banks will run in a"
                  + " visible window");
        }
      }
      BrowserFactory browsers = new BrowserFactory(browser, headed, regularUserAgent);

      // One task per site, each with its own browser and download subdirectory
      List<SiteRunner.Task> tasks = new ArrayList<>();
      for (Site site : opened) {
        KnownSite known = knownSite(site);
        SiteService service = services.get(known);
        Path siteDownloads = downloads.resolve(site.getName().replaceAll("\\s+", "-"));
        Files.createDirectories(siteDownloads);
        tasks.add(
            new SiteRunner.Task(
                site.getName(),
                () ->
                    read(
                        service,
                        () -> browsers.create(known.profile(), siteDownloads),
                        site,
                        siteDownloads,
                        screenshotsDirectory)));
      }

      boolean sequential = runsSequentially(args.containsOption("sequential"), browser);
      logger.info(
          "Reading {} sites {}", tasks.size(), sequential ? "one at a time" : "in parallel");
      SiteRunner.Outcome outcome = SiteRunner.run(tasks, sequential);
      // what was read may be incomplete
      stopIfInterrupted();
      PriceSyncService priceSync = priceSync(args);
      if (!dryRun) {
        // from here on, stopping the run must not lose them
        priceSync.keep(outcome.prices());
      }

      // keep going even if some banks fail
      if (!outcome.problems().isEmpty()) {
        logger.error("╔══════════════════════════════════════╗");
        logger.error("║         SCRAPING FAILURES            ║");
        logger.error("╠══════════════════════════════════════╣");
        outcome.problems().forEach(p -> logger.error("║  ✗ {}", p));
        logger.error("╚══════════════════════════════════════╝");
      }
      if (outcome.allFailed()) {
        throw new RuntimeException("All banks failed — no statements to process");
      }
      List<Statement> statements = outcome.statements();

      // Apply per-account currency overrides
      statements.forEach(s -> {
        Account account = accountSettings.get(s.getAccountNumber());
        if (account != null && account.getCurrency() != null) s.setCurrency(account.getCurrency());
      });

      // by Banktivity account; the steps below only keep the transactions
      Map<String, InvestmentDownload> investments = new LinkedHashMap<>();
      Map<String, Map<String, String>> funds = new HashMap<>();
      for (Statement s : statements) {
        if (s.getInvestment() == null) continue;
        Account account = accountSettings.get(s.getAccountNumber());
        investments.put(account.getBanktivityAccount(), s.getInvestment());
        funds.put(account.getBanktivityAccount(), account.getFunds());
      }

      statements = statementsFilterService.filterStatements(statements, startingDate);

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
              cashAccounts(sites));
      investments.forEach((account, download) ->
          download
              .toReport()
              .forEach(note -> {
                plan.note("Not created, to check by hand: " + account, note);
                logger.warn("Not created in [{}]: {}", account, note);
              }));
      banktivityAccounts(sites).stream()
          .filter(a -> !plan.getItemsByAccount().containsKey(a))
          .forEach(plan::notDownloaded);
      if (dryRun) {
        compareHoldings(investments, funds)
            .forEach((account, differences) ->
                differences.forEach(d ->
                    plan.note(
                        "The bank's holdings and Banktivity, before this import: " + account, d)));
        writeReport(args, "import-plan", plan.toMarkdown());
        logger.info("Dry run: nothing was written to Banktivity");
      } else {
        stopIfInterrupted();
        succeeded =
            importIntoBanktivity(plan, accountSettings, dedupReport, importDirectory(args))
                && unreadableAccounts(dedupReport).isEmpty()
                && !openBrowsers.isClosing();
        // Transactions before prices: creating a trade may write its own price for that day. All
        // sites are done, so nothing else reads the terminal when this asks to quit Banktivity.
        // Once interrupted, the write is refused and the prices stay pending.
        syncPrices(priceSync, outcome.prices());
        compareHoldings(investments, funds);
      }
    } finally {
      FileUtils.deleteDirectory(downloads.toFile());
    }
    if (!succeeded) System.exit(1);
  }

  /** What couldn't be written waits next to the config. */
  private PriceSyncService priceSync(ApplicationArguments args) {
    Path pending =
        Path.of(args.getOptionValues("json").get(0))
            .toAbsolutePath()
            .resolveSibling("pending-prices.json");
    return new PriceSyncService(
        banktivityService,
        banktivityWriter,
        new PendingPrices(pending),
        new BufferedReader(new InputStreamReader(System.in)));
  }

  private void syncPrices(PriceSyncService priceSync, List<FundPrice> prices) {
    SyncSummary summary = priceSync.sync(prices);
    logger.info(
        "Banktivity: {} prices imported, {} updated, {} unchanged, {} pending",
        summary.imported(),
        summary.updated(),
        summary.unchanged(),
        summary.pending());
  }

  /** Ends the run as a failure once the application is stopping, e.g. after Ctrl-C. */
  private void stopIfInterrupted() {
    if (openBrowsers.isClosing()) {
      throw new IllegalStateException("Run interrupted: nothing was written to Banktivity");
    }
  }

  /**
   * By investment account, the account its cash most likely comes from: the only debit account of
   * the same site. Both are names in Banktivity.
   */
  static Map<String, String> cashAccounts(List<Site> sites) {
    Map<String, String> cashAccounts = new HashMap<>();
    for (Site site : sites) {
      List<String> debit =
          site.getAccounts().stream()
              .filter(a -> Account.DEBIT.equals(a.getType()))
              .map(Account::getBanktivityAccount)
              .toList();
      if (debit.size() != 1) continue;
      site.getAccounts().stream()
          .filter(a -> Account.INVESTMENT.equals(a.getType()) && a.importsTransactions())
          .forEach(a -> cashAccounts.put(a.getBanktivityAccount(), debit.get(0)));
    }
    return cashAccounts;
  }

  /** The differences by Banktivity account, which are logged too. */
  private Map<String, List<String>> compareHoldings(
      Map<String, InvestmentDownload> investments, Map<String, Map<String, String>> funds) {
    Map<String, List<String>> result = new LinkedHashMap<>();
    investments.forEach((account, download) -> {
      List<String> differences;
      try {
        differences =
            HoldingsComparison.differences(
                download, banktivityService.position(account), funds.get(account));
      } catch (BanktivityException e) {
        differences = List.of("Could not be compared: " + e.getMessage());
      }
      if (differences.isEmpty()) logger.info("[{}] agrees with the bank's holdings", account);
      differences.forEach(
          d -> logger.warn("[{}] differs from the bank's holdings: {}", account, d));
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

  /** The Banktivity accounts the sites' transactions go to. */
  static List<String> banktivityAccounts(List<Site> sites) {
    return sites.stream()
        .flatMap(site -> site.getAccounts().stream())
        .map(Account::getBanktivityAccount)
        .filter(a -> a != null && !a.isBlank())
        .distinct()
        .toList();
  }

  /** What the config says about each account whose transactions are imported, by its id. */
  static Map<String, Account> accountSettings(List<Site> sites) {
    Map<String, Account> settings = new HashMap<>();
    sites.stream()
        .flatMap(site -> site.getAccounts().stream())
        .filter(Account::importsTransactions)
        .forEach(account -> settings.put(account.getId(), account));
    return settings;
  }

  /** What reads each site. A site left out of the switch doesn't compile. */
  Map<KnownSite, SiteService> siteServices() {
    Map<KnownSite, SiteService> services = new EnumMap<>(KnownSite.class);
    for (KnownSite site : KnownSite.values()) {
      SiteService service =
          switch (site) {
            case METRO -> metroService;
            case CREDIT_MUTUEL -> creditMutService;
            case AMEX -> amexService;
            case REVOLUT -> revolutService;
            case COMM_BANK -> commBankService;
            case WESTPAC -> westpacService;
            case UOB -> uobService;
            case OCBC -> ocbcService;
            case GREAT_EASTERN -> greatEasternService;
            case ROYAL_LONDON -> royalLondonService;
            case YAHOO -> yahooService;
          };
      services.put(site, service);
    }
    return services;
  }

  /** The sites a browser is opened for: something is wanted from them. */
  static List<Site> sitesToOpen(List<Site> sites) {
    return sites.stream().filter(site -> !Wanted.of(site, Only.EVERYTHING).nothing()).toList();
  }

  /** Safari only allows one automated session at a time. */
  static boolean runsSequentially(boolean sequentialOption, Browser browser) {
    return sequentialOption || browser == Browser.SAFARI;
  }

  /** The config check has already refused the names that aren't known. */
  private static KnownSite knownSite(Site site) {
    return KnownSite.find(site.getName())
        .orElseThrow(() -> new IllegalStateException("Unknown site " + site.getName()));
  }

  /** Reads one site in a browser of its own. */
  private SiteResult read(
      SiteService service,
      Supplier<WebDriver> browser,
      Site site,
      Path downloads,
      File screenshotsDirectory)
      throws Exception {
    WebDriver driver = openBrowsers.open(browser);
    try {
      return service.download(driver, site, downloads, Wanted.of(site, Only.EVERYTHING));
    } catch (Exception e) {
      // when interrupted, the failure is only the browser being closed
      if (!openBrowsers.isClosing()) {
        saveErrorScreenshot(driver, site.getName(), screenshotsDirectory);
      }
      throw e;
    } finally {
      openBrowsers.close(driver);
    }
  }

  /** The sites of the config file. Stops the run when it can't be read. */
  private List<Site> readConfig(String jsonFilePath) throws IOException {
    try {
      return ConfigReader.read(Files.readString(Path.of(jsonFilePath)));
    } catch (ConfigException e) {
      refuse(jsonFilePath, e.problems());
      throw new IllegalStateException(e);
    }
  }

  private void refuse(String jsonFilePath, List<String> problems) {
    logger.error("╔══════════════════════════════════════╗");
    logger.error("║  CONFIGURATION PROBLEMS — NOT RUN    ║");
    logger.error("╚══════════════════════════════════════╝");
    logger.error("In [{}]:", new File(jsonFilePath).getAbsolutePath());
    problems.forEach(p -> logger.error("  - {}", p));
    System.exit(-1);
  }

  private static LocalDate rulesSince(ApplicationArguments args) {
    return args.containsOption("rules-since")
        ? LocalDate.parse(args.getOptionValues("rules-since").get(0))
        : LocalDate.now().minusMonths(6);
  }

  /**
   * Read-only: compares Banktivity's import rules with what was kept on the imported transactions
   * of every account that sets banktivityAccount, and writes the suggestions. Nothing is scraped.
   */
  private void runRulesReport(ApplicationArguments args) throws IOException {
    if (!args.containsOption("json")) {
      logger.error("Option --json is mandatory: the accounts to analyse come from it");
      System.exit(-1);
    }
    String jsonFilePath = args.getOptionValues("json").get(0);
    List<String> accounts = banktivityAccounts(readConfig(jsonFilePath));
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
