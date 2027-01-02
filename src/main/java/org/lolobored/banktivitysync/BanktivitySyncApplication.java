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
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.function.Consumer;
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
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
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
import org.lolobored.banktivitysync.service.dividends.DividendMatches;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.dividends.DividendTable;
import org.lolobored.banktivitysync.service.filter.StatementsFilterService;
import org.lolobored.banktivitysync.service.investment.HoldingsComparison;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentPlanner;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.otp.MessagesOtpReader;
import org.lolobored.banktivitysync.service.otp.OtpGate;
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
import org.lolobored.banktivitysync.utils.Screenshots;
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
  @Autowired private InvestmentPlanner investmentPlanner;
  @Autowired private DividendService dividendService;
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
    int code = start(args, a -> SpringApplication.run(BanktivitySyncApplication.class, a));
    if (code != 0) System.exit(code);
  }

  /**
   * Starts the program, unless an argument is refused: Spring would already act on some of them,
   * such as --logging.file.name.
   *
   * @return the exit code
   */
  static int start(String[] args, Consumer<String[]> program) {
    Optional<String> problem = Options.problem(List.of(args));
    if (problem.isPresent()) {
      System.err.println("Nothing was done: " + problem.get());
      return 1;
    }
    program.accept(args);
    return 0;
  }

  @Override
  public void run(ApplicationArguments args) throws Exception {
    Optional<String> refusal = refusedCombination(args);
    if (refusal.isPresent()) {
      logger.error("Nothing was done: {}", refusal.get());
      exit(1);
    }
    if (args.containsOption("rules-report")) {
      runRulesReport(args);
      return;
    }
    if (args.containsOption("undo-import")) {
      if (!args.containsOption("json") && !args.containsOption("import-backups")) {
        logger.error("--undo-import needs --json or --import-backups to find the last import");
        exit(1);
      }
      configureBanktivity(args);
      DirectImporter.Undo undo = directImporter.undoLast(importDirectory(args));
      undo.report().forEach(logger::info);
      if (!undo.finished()) exit(1);
      return;
    }
    int code = sync(args);
    if (code != 0) exit(code);
  }

  /**
   * An undo deletes from the vault at once, and a report reads everything: what would limit either
   * must not be silently ignored.
   */
  private static Optional<String> refusedCombination(ApplicationArguments args) {
    if (args.containsOption("undo-import")) {
      if (args.containsOption("import-plan")) {
        return Optional.of(
            "--undo-import can't be combined with a dry run (--dry-run or --import-plan), as it"
                + " always deletes. Use --undo-import alone to undo the last import");
      }
      if (args.containsOption("only")) {
        return Optional.of(
            "--undo-import can't be combined with --only. Use --undo-import alone: it deletes the"
                + " last import's transactions, and never prices");
      }
      if (args.containsOption("rules-report")) {
        return Optional.of(
            "--undo-import can't be combined with --rules-report. Run them one after the other");
      }
    }
    if (args.containsOption("rules-report") && args.containsOption("only")) {
      return Optional.of(
          "--rules-report can't be combined with --only. Leave --only out: nothing is downloaded"
              + " for the report");
    }
    return Optional.empty();
  }

  /**
   * Reads the sites, then writes the transactions and the prices.
   *
   * @return the exit code
   */
  private int sync(ApplicationArguments args) throws Exception {
    Only only;
    try {
      only = Only.of(args);
    } catch (IllegalArgumentException e) {
      logger.error(e.getMessage());
      return 1;
    }
    ConfigReader.Config config = checkedConfig(args);
    List<Site> sites = config.sites();
    boolean dryRun = args.containsOption("import-plan");
    LocalDate startingDate = startingDate(args);
    Browser browser = browser(args);
    // only to refuse a wrong date now, rather than after the logins
    rulesSince(args);
    setUpOneTimePasswords(args);

    if (only == Only.EVERYTHING) {
      sites.stream()
          .filter(site -> Wanted.of(site, only).nothing())
          .forEach(
              site -> logger.warn("Site [{}] has nothing to download: skipped", site.getName()));
    }
    List<Site> opened = sitesToOpen(sites, only);
    if (opened.isEmpty()) logger.warn("No site has anything to read for this run");
    List<Site> withTransactions =
        opened.stream().filter(site -> Wanted.of(site, only).transactions()).toList();

    if (!withTransactions.isEmpty() && !dryRun) {
      Optional<String> notReady = directImporter.whyNotReady(sitesWithPolicies(withTransactions));
      if (notReady.isPresent()) {
        logger.error("Not run, nothing was downloaded: {}", notReady.get());
        return 1;
      }
    }

    if (opened.stream().anyMatch(site -> StringUtils.isNotEmpty(site.getBitwarden()))) {
      bitwardenService.checkVaultAccess();
    }
    for (Site site : opened) {
      bitwardenService.resolveCredentials(site);
    }

    SiteRunner.Outcome outcome = readSites(args, opened, only, browser);
    // what was read may be incomplete
    stopIfInterrupted();

    SyncRun.Summary summary = new SyncRun.Summary();
    outcome.problems().forEach(summary::problem);
    if (outcome.allFailed()) summary.problem("No site could be read");

    PriceSyncService priceSync = priceSync(args);
    if (!dryRun && only != Only.TRANSACTIONS) {
      // from here on, stopping the run must not lose them
      priceSync.keep(outcome.prices());
    }

    ImportPlan plan = new ImportPlan();
    List<Path> importedFiles = new ArrayList<>();
    boolean succeeded =
        SyncRun.write(
            openBrowsers::isClosing,
            summary.recording(
                "Transactions",
                () ->
                    withTransactions.isEmpty()
                        || importTransactions(
                            args,
                            withTransactions,
                            policies(withTransactions, config.disabledPolicies()),
                            outcome,
                            startingDate,
                            plan,
                            importedFiles,
                            summary)),
            summary.recording(
                "Prices",
                () -> {
                  if (only == Only.TRANSACTIONS) return true;
                  if (dryRun) {
                    PriceSyncService.Preview preview = priceSync.preview(outcome.prices());
                    plan.prices(preview.changes());
                    preview.problems().forEach(summary::problem);
                  } else {
                    // all sites are done, so nothing else reads the terminal when this asks to
                    // quit Banktivity
                    SyncSummary prices = priceSync.sync(outcome.prices());
                    summary.prices(prices);
                    return prices.pendingSaved();
                  }
                  return true;
                }));
    summary.dividends(plan.getHeldCredits());
    summary.policyTrades(plan.getHeldTrades());
    if (openBrowsers.isClosing()) summary.problem("The run was interrupted before its end");
    else deleteFiles(importedFiles);

    if (dryRun) {
      summary.problems().forEach(problem -> plan.note("Problems", problem));
      try {
        writeReport(args, "import-plan", plan.toMarkdown());
      } catch (IOException e) {
        summary.problem("The import plan could not be written: " + e.getMessage());
        succeeded = false;
      }
    }
    show(summary, dryRun);
    return succeeded && !outcome.allFailed() ? 0 : 1;
  }

  /** The config, its sites once checked. Stops the run if there is any problem. */
  private ConfigReader.Config checkedConfig(ApplicationArguments args) throws IOException {
    if (!args.containsOption("json")) {
      logger.error(
          "Option --json is mandatory and should contain the json config file path for the sites");
      exit(1);
    }
    String jsonFilePath = args.getOptionValues("json").get(0);
    logger.info("JSON file [" + new File(jsonFilePath).getAbsolutePath() + "]");
    if (!new File(jsonFilePath).exists()) {
      logger.error("JSON file does not exists at [" + jsonFilePath + "]");
      exit(1);
    }
    ConfigReader.Config config = readConfig(jsonFilePath);
    configureBanktivity(args);
    List<String> problems = configValidationService.validate(config.sites());
    if (!problems.isEmpty()) refuse(jsonFilePath, problems);
    return config;
  }

  private void configureBanktivity(ApplicationArguments args) {
    banktivityService.configure(
        args.containsOption("banktivity-cli")
            ? args.getOptionValues("banktivity-cli").get(0)
            : null,
        args.containsOption("banktivity-vault")
            ? args.getOptionValues("banktivity-vault").get(0)
            : null);
  }

  /** Transactions before this date are left out. {@link Options} has checked the values. */
  private LocalDate startingDate(ApplicationArguments args) {
    LocalDate startingDate = LocalDate.parse("1970-01-01");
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
      LocalDate comparableDate = LocalDate.parse(args.getOptionValues("date").get(0));
      if (comparableDate.isAfter(startingDate)) startingDate = comparableDate;
    }
    return startingDate;
  }

  private static Browser browser(ApplicationArguments args) {
    if (!args.containsOption("browser")) return Browser.CHROME;
    return Browser.named(args.getOptionValues("browser").get(0)).orElseThrow();
  }

  private void setUpOneTimePasswords(ApplicationArguments args) {
    if (args.containsOption("otp-file")) {
      otpGate.setFileMode(true);
      logger.info("OTP mode: file-based (/tmp/<site>-otp.txt)");
    }
    if (args.containsOption("otp-messages")) {
      otpGate.setMessagesMode(
          new MessagesOtpReader(MessagesOtpReader.DEFAULT_DB), OTP_TIMEOUT, OTP_POLL_INTERVAL);
    }
  }

  /** Reads the sites, each with its own browser and download folder. */
  private SiteRunner.Outcome readSites(
      ApplicationArguments args, List<Site> opened, Only only, Browser browser) throws Exception {
    boolean headed = args.containsOption("headed");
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
    Map<KnownSite, SiteService> services = siteServices();
    File screenshotsDirectory = Screenshots.directory(args);
    Path downloads = Files.createTempDirectory("statements");
    try {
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
                        Wanted.of(site, only),
                        screenshotsDirectory)));
      }
      boolean sequential = runsSequentially(args.containsOption("sequential"), browser);
      logger.info(
          "Reading {} sites {}", tasks.size(), sequential ? "one at a time" : "in parallel");
      return SiteRunner.run(tasks, sequential);
    } finally {
      try {
        delete(downloads);
      } catch (IOException | RuntimeException e) {
        // what was read matters more
        logger.warn("Could not delete [{}]: {}", downloads, e.getMessage());
      }
    }
  }

  /**
   * Fills the plan with the transactions Banktivity doesn't have, and creates them unless this is a
   * dry run.
   *
   * @param sites those read for their transactions
   * @param policies those whose dividends' credits are recognised
   * @param outcome what was read, with the dividends and trades of these policies
   * @param importedFiles gets the files downloaded by hand of which nothing is left to import
   * @return whether all went well
   */
  private boolean importTransactions(
      ApplicationArguments args,
      List<Site> sites,
      List<Account> policies,
      SiteRunner.Outcome outcome,
      LocalDate startingDate,
      ImportPlan plan,
      List<Path> importedFiles,
      SyncRun.Summary summary)
      throws IOException {
    boolean dryRun = args.containsOption("import-plan");
    List<Statement> downloaded = outcome.statements();
    List<Statement> statements = downloaded;
    Map<String, Account> accountSettings = accountSettings(sites);

    // Apply per-account currency overrides
    statements.forEach(s -> {
      Account account = accountSettings.get(s.getAccountNumber());
      if (account != null && account.getCurrency() != null) s.setCurrency(account.getCurrency());
    });

    // with every credit, so that the dividend of one Banktivity has isn't taken for another's
    DividendMatches matches =
        dividendService.match(policies, outcome.dividends(), statements, LocalDate.now());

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
    Set<String> unreadable = unreadableAccounts(dedupReport);
    unreadable.forEach(id ->
        summary.problem(
            "["
                + accountSettings.get(id).getBanktivityAccount()
                + "] could not be read in Banktivity: nothing is imported into it"));

    dedupReport
        .getConfirmed()
        .forEach(c ->
            plan.addMatch(
                new ImportPlan.Match(
                    c.banktivityAccount(),
                    c.entry().lineId(),
                    c.entry().date(),
                    c.entry().title(),
                    c.transaction())));
    dedupReport
        .getUnsure()
        .forEach(entry -> {
          plan.note("Left uncleared, to check by hand", entry);
          logger.info("Left uncleared, to check by hand: {}", entry);
        });

    boolean tradesCompared = planTrades(plan, outcome, startingDate, summary);
    fill(
        plan,
        args,
        statements,
        accountSettings,
        unreadable,
        cashAccounts(sites),
        policies,
        matches,
        dedupReport,
        summary);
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
    dividendService.noteExpected(plan, matches);

    if (dryRun) {
      compareHoldings(investments, funds)
          .forEach((account, differences) ->
              differences.forEach(d ->
                  plan.note(
                      "The bank's holdings and Banktivity, before this import: " + account, d)));
      return plan.getErrors().isEmpty() && unreadable.isEmpty() && tradesCompared;
    }
    if (openBrowsers.isClosing()) return false;
    Set<String> waiting = new HashSet<>(plan.getHeldAccounts());
    boolean imported =
        importIntoBanktivity(
            plan, accountSettings, dedupReport, importDirectory(args), waiting, summary);
    compareHoldings(investments, funds);
    if (!imported || !unreadable.isEmpty()) return false;
    downloaded.stream()
        .filter(s -> s.getSource() != null)
        .filter(s -> nothingLeft(s, accountSettings, startingDate, waiting))
        .forEach(s -> importedFiles.add(s.getSource()));
    return tradesCompared;
  }

  /**
   * Adds the purchases, fees and reinvested dividends of policies that Banktivity doesn't have.
   * They don't depend on any bank.
   *
   * @return whether Banktivity's could be read for every policy's account
   */
  private boolean planTrades(
      ImportPlan plan,
      SiteRunner.Outcome outcome,
      LocalDate startingDate,
      SyncRun.Summary summary) {
    outcome
        .toCheck()
        .forEach((account, notes) ->
            notes.forEach(note -> {
              plan.holdTrade(account, note);
              logger.warn("Not created in [{}]: {}", account, note);
            }));
    Map<String, List<PolicyTrade>> byAccount =
        outcome.trades().stream()
            .filter(trade -> !trade.date().isBefore(startingDate))
            .collect(
                Collectors.groupingBy(
                    PolicyTrade::banktivityAccount, LinkedHashMap::new, Collectors.toList()));
    boolean compared = true;
    for (var account : byAccount.entrySet()) {
      List<PolicyTrade> trades = account.getValue();
      LocalDate from =
          trades.stream()
              .map(trade -> trade.date().minusDays(trade.dateTolerance()))
              .min(Comparator.naturalOrder())
              .orElseThrow();
      try {
        investmentPlanner.addTrades(
            plan,
            trades,
            Map.of(account.getKey(), banktivityService.trades(account.getKey(), from)));
      } catch (BanktivityException e) {
        summary.problem(
            "["
                + account.getKey()
                + "] could not be read in Banktivity, so nothing read on the policy's site is created in it: "
                + e.getMessage());
        compared = false;
      }
    }
    return compared;
  }

  /** Whether Banktivity now has every transaction of a statement, in a run that succeeded. */
  private static boolean nothingLeft(
      Statement statement,
      Map<String, Account> accountSettings,
      LocalDate startingDate,
      Set<String> waiting) {
    Account account = accountSettings.get(statement.getAccountNumber());
    return account != null
        && !waiting.contains(account.getBanktivityAccount())
        && statement.getTransactions().stream()
            .noneMatch(tx -> tx.getDate().isBefore(startingDate));
  }

  private void deleteFiles(List<Path> files) {
    for (Path file : files) {
      try {
        Files.delete(file);
        logger.info("Deleted [{}], which is imported", file);
      } catch (IOException e) {
        logger.warn(
            "Could not delete [{}], which is imported ({})", file, e.getClass().getSimpleName());
      }
    }
  }

  private void show(SyncRun.Summary summary, boolean dryRun) {
    logger.info("Summary");
    if (dryRun) logger.info("  Dry run: nothing was written to Banktivity");
    summary.results().forEach(result -> logger.info("  {}", result));
    summary.problems().forEach(problem -> logger.error("  Problem: {}", problem));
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

  /**
   * Creates the plan's transactions in Banktivity, and returns whether all went well.
   *
   * @param waiting gets the Banktivity accounts with a transfer left for a later run
   */
  private boolean importIntoBanktivity(
      ImportPlan plan,
      Map<String, Account> accountSettings,
      DedupReport dedupReport,
      Path directory,
      Set<String> waiting,
      SyncRun.Summary summary) {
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
                    : TransactionDeduplicationService.dateTolerance(a)));
    Map<Transaction, String> warnings = dedupReport.possibleDuplicates();

    DirectImporter.Result result =
        directImporter.run(plan, dateTolerance, warnings, directory, LocalDate.now());
    waiting.addAll(result.waitingAccounts());
    summary.transactions(result.created(), result.matched(), result.failed().size());
    if (result.alreadyThere() > 0) {
      logger.info("Transfers already there from the other account: {}", result.alreadyThere());
    }
    if (result.waiting() > 0) {
      logger.info("Recent transfers left for a later run: {}", result.waiting());
    }
    result.toCheck().forEach(c -> logger.info("To check: {}", c));
    result.failed().forEach(f -> logger.error("Not imported: {}", f));
    // the summary already says that the run was interrupted
    if (result.error() != null && !result.error().equals(WriteGuard.INTERRUPTED)) {
      summary.problem("The import stopped: " + result.error());
    }
    if (result.error() == null && result.failed().isEmpty()) return true;
    logger.error("What wasn't imported is tried again on the next run");
    return false;
  }

  /**
   * Fills the plan with what an import creates: for every account Banktivity could be read for, the
   * transactions left after duplicate detection with the payee and category they get. Nothing is
   * written to Banktivity here. If it can't be read, the plan only holds errors.
   */
  private void fill(
      ImportPlan plan,
      ApplicationArguments args,
      List<Statement> statements,
      Map<String, Account> accountSettings,
      Set<String> excludedAccounts,
      Map<String, String> cashAccounts,
      List<Account> policies,
      DividendMatches matches,
      DedupReport dedupReport,
      SyncRun.Summary summary) {
    Map<Statement, String> banktivityAccountOf = new LinkedHashMap<>();
    for (Statement statement : statements) {
      Account account = accountSettings.get(statement.getAccountNumber());
      if (!excludedAccounts.contains(statement.getAccountNumber())) {
        banktivityAccountOf.put(statement, account.getBanktivityAccount());
      }
    }
    if (banktivityAccountOf.isEmpty()) {
      if (plan.getReady().isEmpty()) logger.warn("Nothing to import");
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
          int daysBefore = TransferPairer.MAX_DAYS_APART;
          if (!policies.isEmpty()) {
            // a dividend may have been entered by hand on its payment date
            daysBefore =
                banktivityAccountOf.keySet().stream()
                    .map(s -> accountSettings.get(s.getAccountNumber()))
                    .mapToInt(TransactionDeduplicationService::dateTolerance)
                    .map(tolerance -> DividendTable.MAX_DAYS + tolerance)
                    .reduce(daysBefore, Math::max);
          }
          LocalDate from = earliest.minusDays(daysBefore);
          for (String account : new LinkedHashSet<>(banktivityAccountOf.values())) {
            existing.put(account, banktivityService.lines(account, from));
          }
        }
        DividendMatches toPlan =
            dividendService.compare(
                matches,
                policies,
                banktivityAccountOf.keySet(),
                accountSettings,
                existing,
                dedupReport);
        banktivityAccountOf.forEach((statement, banktivityAccount) -> {
          plan.account(banktivityAccount, statement.getCurrency());
          statement
              .getTransactions()
              .forEach(tx -> {
                if (tx.getInvestment() != null) {
                  investmentPlanner.add(
                      plan, banktivityAccount, tx, cashAccounts.get(banktivityAccount));
                } else if (!dividendService.plan(plan, banktivityAccount, tx, toPlan)) {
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
        summary.problem("The import could not be prepared: " + e.getMessage());
        banktivityAccountOf.values().forEach(a -> plan.error(a, e.getMessage()));
      }
    }
  }

  /** The Banktivity accounts the sites' transactions go to. */
  static List<String> banktivityAccounts(List<Site> sites) {
    return sites.stream()
        // a policy's account gets no bank transaction, nor the other side of a transfer
        .filter(site -> !knownSite(site).hasPolicies())
        .flatMap(site -> site.getAccounts().stream())
        .map(Account::getBanktivityAccount)
        .filter(a -> a != null && !a.isBlank())
        .distinct()
        .toList();
  }

  /** Those of these sites with a policy whose transactions are imported. */
  private static Set<KnownSite> sitesWithPolicies(List<Site> sites) {
    return sites.stream()
        .filter(site -> site.getAccounts().stream().anyMatch(Account::importsTransactions))
        .map(BanktivitySyncApplication::knownSite)
        .filter(KnownSite::hasPolicies)
        .collect(Collectors.toSet());
  }

  /** The sites' policies whose dividends reach a bank account, and the disabled ones. */
  private static List<Account> policies(List<Site> sites, List<Account> disabled) {
    List<Account> policies = new ArrayList<>(disabled);
    sites.stream()
        .filter(BanktivitySyncApplication::paysDividendsElsewhere)
        .flatMap(site -> site.getAccounts().stream())
        .filter(Account::importsTransactions)
        .forEach(policies::add);
    return policies;
  }

  private static boolean paysDividendsElsewhere(Site site) {
    return KnownSite.find(site.getName()).map(KnownSite::paysDividendsElsewhere).orElse(false);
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
  static List<Site> sitesToOpen(List<Site> sites, Only only) {
    return sites.stream().filter(site -> !Wanted.of(site, only).nothing()).toList();
  }

  /** Overridden by the tests, as is {@link #exit}. */
  void delete(Path folder) throws IOException {
    FileUtils.deleteDirectory(folder.toFile());
  }

  /** Overridden by the tests, which have to go on. */
  void exit(int code) {
    System.exit(code);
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
      Wanted wanted,
      File screenshotsDirectory)
      throws Exception {
    WebDriver driver = openBrowsers.open(browser);
    try {
      return service.download(driver, site, downloads, wanted);
    } catch (Exception e) {
      // when interrupted, the failure is only the browser being closed
      if (!openBrowsers.isClosing()) {
        Screenshots.save(driver, site.getName(), screenshotsDirectory);
      }
      throw e;
    } finally {
      try {
        openBrowsers.close(driver);
      } catch (RuntimeException e) {
        // what was read matters more
        logger.warn("Could not close the browser of [{}]: {}", site.getName(), e.getMessage());
      }
    }
  }

  /** The config file. Stops the run when it can't be read. */
  private ConfigReader.Config readConfig(String jsonFilePath) throws IOException {
    try {
      return ConfigReader.readConfig(Files.readString(Path.of(jsonFilePath)));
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
    exit(1);
  }

  private LocalDate rulesSince(ApplicationArguments args) {
    if (args.containsOption("rules-since")) {
      try {
        return LocalDate.parse(args.getOptionValues("rules-since").get(0));
      } catch (DateTimeParseException e) {
        logger.error("--rules-since needs a date: --rules-since=yyyy-MM-dd");
        exit(1);
      }
    }
    return LocalDate.now().minusMonths(6);
  }

  /**
   * Read-only: compares Banktivity's import rules with what was kept on the imported transactions
   * of every account that sets banktivityAccount, and writes the suggestions. Nothing is scraped.
   */
  private void runRulesReport(ApplicationArguments args) throws IOException {
    if (!args.containsOption("json")) {
      logger.error("Option --json is mandatory: the accounts to analyse come from it");
      exit(1);
    }
    String jsonFilePath = args.getOptionValues("json").get(0);
    List<String> accounts = banktivityAccounts(readConfig(jsonFilePath).sites());
    if (accounts.isEmpty()) {
      logger.error(
          "No enabled account in [{}] sets \"banktivityAccount\" (policies of great eastern and"
              + " royal london don't count): nothing to analyse",
          jsonFilePath);
      exit(1);
    }
    configureBanktivity(args);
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
}
