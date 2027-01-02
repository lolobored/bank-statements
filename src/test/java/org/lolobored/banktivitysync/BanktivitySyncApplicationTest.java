package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.lolobored.banktivitysync.service.bitwarden.BitwardenService;
import org.lolobored.banktivitysync.service.browser.BrowserFactory.Browser;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.lolobored.banktivitysync.service.conversion.impl.RevolutCSVConversionServiceImpl;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.directimport.DirectImporter;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.dividends.impl.DividendServiceImpl;
import org.lolobored.banktivitysync.service.filter.StatementsFilterService;
import org.lolobored.banktivitysync.service.filter.impl.StatementsFilterServiceImpl;
import org.lolobored.banktivitysync.service.investment.InvestmentPlanner;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.PendingPrices;
import org.lolobored.banktivitysync.service.rules.CategorizationService;
import org.lolobored.banktivitysync.service.rules.Categorizer;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.lolobored.banktivitysync.service.scrapers.OCBCService;
import org.lolobored.banktivitysync.service.scrapers.UOBService;
import org.lolobored.banktivitysync.service.scrapers.impl.RevolutServiceImpl;
import org.lolobored.banktivitysync.service.sites.Only;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.prices.GreatEasternService;
import org.lolobored.banktivitysync.service.sites.prices.RoyalLondonService;
import org.lolobored.banktivitysync.service.sites.prices.YahooService;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(OutputCaptureExtension.class)
class BanktivitySyncApplicationTest {

  @TempDir Path directory;

  private boolean cleanupFails;

  /** Runs once the sites are read and their files deleted. */
  private Runnable beforeKeeping = () -> {};

  private Consumer<DedupReport> dedupDecides = report -> {};

  private ImportSuggestion suggestion =
      new ImportSuggestion("shop", null, null, false, "rule", List.of());

  private String uobAccount = "";

  private Runnable whenImporting = () -> {};
  private BanktivityException importFails;

  /** Ends the run in place of the JVM. */
  private static class Exit extends RuntimeException {
    Exit(int code) {
      super("exit code " + code);
    }
  }

  private final BanktivitySyncApplication application =
      new BanktivitySyncApplication() {
        @Override
        void exit(int code) {
          throw new Exit(code);
        }

        @Override
        void delete(Path folder) throws IOException {
          super.delete(folder);
          beforeKeeping.run();
          if (cleanupFails) throw new IOException("busy");
        }
      };
  private final UOBService uobService = mock(UOBService.class);
  private final YahooService yahooService = mock(YahooService.class);
  private final OpenBrowsers openBrowsers = mock(OpenBrowsers.class);
  private final StatementsFilterService filter = mock(StatementsFilterService.class);
  private final BanktivityService banktivity = mock(BanktivityService.class);
  private final BanktivityWriter writer = mock(BanktivityWriter.class);
  private final Categorizer categorizer = mock(Categorizer.class);
  private final OCBCService ocbcService = mock(OCBCService.class);
  private final GreatEasternService greatEasternService = mock(GreatEasternService.class);
  private final RoyalLondonService royalLondonService = mock(RoyalLondonService.class);
  private final BitwardenService bitwarden = mock(BitwardenService.class);
  private final WebDriver driver =
      mock(WebDriver.class, withSettings().extraInterfaces(TakesScreenshot.class));

  @Test
  void onlyALineNothingElseMatchedIsAPossibleDuplicate() {
    Transaction weekly = new Transaction();
    Transaction suspect = new Transaction();
    DedupReport report = new DedupReport();
    DedupReport.AccountSection section =
        report.section("1", DedupReport.Mode.BANKTIVITY, "ocbc-savings");
    section.created(weekly, credited, "same amount last week" + DedupReport.MATCHED_ELSEWHERE);
    section.created(suspect, credited, "same amount last week");

    Map<Transaction, String> found = report.possibleDuplicates();

    assertThat(found).hasSize(1);
    assertThat(found.keySet().iterator().next()).isSameAs(suspect);
  }

  @Test
  void anInvestmentAccountsCashComesFromTheBanksOnlyDebitAccount() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"ocbc": {"accounts": [
                {"id": "1", "type": "debit", "banktivityAccount": "savings"},
                {"id": "2", "type": "credit", "banktivityAccount": "card"},
                {"id": "3", "type": "investment", "banktivityAccount": "funds"},
                {"id": "4", "type": "investment"}]}}
            """);

    assertThat(BanktivitySyncApplication.cashAccounts(sites)).isEqualTo(Map.of("funds", "savings"));
  }

  @Test
  void banktivityAccountsLeavesOutDisabledSitesAndUnmappedAccounts() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"ocbc": {"accounts": [{"id": "1", "banktivityAccount": "savings"}, {"id": "2"}]},
             "uob": {"accounts": [{"id": "3", "banktivityAccount": "joint"}]},
             "amex": {"enabled": false,
                      "accounts": [{"id": "4", "banktivityAccount": "card"}]}}
            """);

    assertThat(BanktivitySyncApplication.banktivityAccounts(sites))
        .containsExactly("savings", "joint");
  }

  /** Its transactions are never downloaded: a transfer to it has no other side to wait for. */
  @Test
  void aPolicysAccountIsNotOneToPairWith() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"ocbc": {"accounts": [
                {"id": "1", "type": "debit", "banktivityAccount": "savings"},
                {"id": "2", "type": "investment", "banktivityAccount": "funds"}]},
             "great eastern": {"accounts": [
                {"id": "3", "type": "investment", "banktivityAccount": "life insurance"}]}}
            """);

    assertThat(BanktivitySyncApplication.banktivityAccounts(sites))
        .containsExactly("savings", "funds");
  }

  @Test
  void aRulesReportSaysThatPoliciesDoNotCount(CapturedOutput output) {
    String onlyAPolicy =
        """
        {"great eastern": {"accounts": [
            {"id": "3", "type": "investment", "banktivityAccount": "life insurance",
             "funds": {"Example Fund": "GLEX"}}]}}
        """;

    assertThatThrownBy(() -> run(onlyAPolicy, "--rules-report=rules.md")).hasMessage("exit code 1");

    assertThat(output)
        .contains("policies of great eastern and royal london don't count", "nothing to analyse");
  }

  @Test
  void settingsAreFoundByIdAlone() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"ocbc": {"accounts": [
                {"id": "360 Account", "banktivityAccount": "savings", "dateTolerance": 1},
                {"id": "0123", "type": "investment", "funds": {"F": "s"}}]},
             "uob": {"accounts": [{"id": "123-456", "banktivityAccount": "joint"}]}}
            """);

    Map<String, Account> settings = BanktivitySyncApplication.accountSettings(sites);

    assertThat(settings).containsOnlyKeys("360 Account", "123-456");
    assertThat(settings.get("360 Account").getDateTolerance()).isEqualTo(1);
    assertThat(settings.get("123-456").getBanktivityAccount()).isEqualTo("joint");
  }

  @Test
  void everySiteHasAService() {
    assertThat(servicesOfMocks().keySet()).containsExactlyInAnyOrder(KnownSite.values());
  }

  @Test
  void aSiteWithNothingWantedFromItIsNotOpened() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"uob": {"accounts": [{"id": "1"}]},
             "amex": {"accounts": [{"id": "2", "banktivityAccount": "card"}]}}
            """);

    assertThat(BanktivitySyncApplication.sitesToOpen(sites, Only.EVERYTHING))
        .extracting(Site::getName)
        .containsExactly("amex");
  }

  @Test
  void onlyPricesOpensNoBankWithoutFunds() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"uob": {"accounts": [{"id": "1", "banktivityAccount": "joint"}]},
             "ocbc": {"accounts": [{"id": "2", "type": "investment", "banktivityAccount": "funds",
                                    "funds": {"Example Income Fund": "exmpl"}}]},
             "great eastern": {"accounts": [{"id": "3", "type": "investment",
                                             "funds": {"Example Growth Fund": "exgr"}}]},
             "yahoo": {"funds": {"D05.SI": "d05.si"}}}
            """);

    assertThat(BanktivitySyncApplication.sitesToOpen(sites, Only.PRICES))
        .extracting(Site::getName)
        .containsExactly("ocbc", "great eastern", "yahoo");
    assertThat(BanktivitySyncApplication.sitesToOpen(sites, Only.TRANSACTIONS))
        .extracting(Site::getName)
        .containsExactly("uob", "ocbc");
  }

  @Test
  void sitesRunInParallelUnlessAskedOrWithSafari() {
    assertThat(BanktivitySyncApplication.runsSequentially(false, Browser.CHROME)).isFalse();
    assertThat(BanktivitySyncApplication.runsSequentially(false, Browser.FIREFOX)).isFalse();
    assertThat(BanktivitySyncApplication.runsSequentially(true, Browser.CHROME)).isTrue();
    assertThat(BanktivitySyncApplication.runsSequentially(false, Browser.SAFARI)).isTrue();
  }

  @Test
  void statementsReadBeforeTheRunEndsAreProcessed() throws Exception {
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(new Statement()), List.of(), List.of()));

    runWithUobOnly();

    verify(filter).filterStatements(any(), any());
    verify(openBrowsers).close(driver);
    assertThat(directory.resolve("plan.md")).exists();
  }

  @Test
  void nothingIsImportedWhenTheRunIsInterrupted() throws Exception {
    when(openBrowsers.isClosing()).thenReturn(true);
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(new Statement()), List.of(), List.of()));

    assertThatThrownBy(this::runWithUobOnly).hasMessageContaining("interrupted");

    verifyNoInteractions(filter);
    assertThat(directory.resolve("plan.md")).doesNotExist();
  }

  @Test
  void anInterruptedSiteLeavesNoScreenshot() throws Exception {
    when(openBrowsers.isClosing()).thenReturn(true);
    when(uobService.download(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("closed"));

    assertThatThrownBy(this::runWithUobOnly).hasMessageContaining("interrupted");

    verify((TakesScreenshot) driver, never()).getScreenshotAs(any());
  }

  @Test
  void aFailedSiteLeavesAScreenshot() throws Exception {
    File screenshot = Files.writeString(directory.resolve("shot"), "png").toFile();
    when(((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE)).thenReturn(screenshot);
    when(uobService.download(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("down"));

    assertThatThrownBy(this::runWithUobOnly).hasMessage("exit code 1");

    assertThat(directory.toFile().list()).anyMatch(name -> name.startsWith("error-uob-"));
    verify(openBrowsers).close(driver);
  }

  @Test
  void whatWasReadIsImported() throws Exception {
    BanktivityWriter writer = importOneTransaction(new AtomicBoolean());

    verify(writer).importAll(any());
  }

  @Test
  void nothingIsWrittenWhenTheRunIsInterruptedJustBeforeTheImport() throws Exception {
    AtomicBoolean interrupted = new AtomicBoolean();
    // set while the transactions are being prepared, after the sites were read
    assertThatThrownBy(() -> importOneTransaction(interrupted, () -> interrupted.set(true)))
        .hasMessage("exit code 1");

    // the checks before the run read from it: only the writes matter
    verify(writer, never()).importAll(any());
    assertThat(directory.resolve("banktivity-imports")).doesNotExist();
  }

  @Test
  void aDryRunWithSomethingToImportWritesNothingAtAll() throws Exception {
    PendingPrice pending = new PendingPrice("othr", LocalDate.of(2026, 12, 30), BigDecimal.TEN);
    new PendingPrices(pendingFile()).save(List.of(pending));
    byte[] before = Files.readAllBytes(pendingFile());
    Path earlier = Files.createDirectories(directory.resolve("banktivity-imports/an earlier one"));

    importOneTransaction(
        new AtomicBoolean(),
        () -> {},
        List.of(examplePrice()),
        "--import-plan=" + directory.resolve("plan.md"));

    // both would have been written by a real run
    assertThat(Files.readString(directory.resolve("plan.md")))
        .contains("SHOP", "| exgr | 2027-01-01 |", "| othr | 2026-12-30 |");
    verify(writer, never()).importAll(any());
    verify(writer, never()).importPrices(any(), any());
    verify(writer, never()).delete(anyLong());
    assertThat(pendingFile()).hasBinaryContent(before);
    assertThat(earlier.getParent().toFile().list()).containsExactly("an earlier one");
  }

  @Test
  void aFullRunWritesTheTransactionsBeforeThePrices() throws Exception {
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));

    importOneTransaction(new AtomicBoolean(), () -> {}, List.of(examplePrice()));

    InOrder order = inOrder(writer);
    order.verify(writer).importAll(any());
    order.verify(writer).importPrices(eq("exgr"), any());
  }

  private BanktivityWriter importOneTransaction(AtomicBoolean interrupted) throws Exception {
    return importOneTransaction(interrupted, () -> {});
  }

  private BanktivityWriter importOneTransaction(AtomicBoolean interrupted, Runnable whilePreparing)
      throws Exception {
    return importOneTransaction(interrupted, whilePreparing, List.of());
  }

  /** A run that isn't a dry run, with a real importer writing to {@link #writer}. */
  private BanktivityWriter importOneTransaction(
      AtomicBoolean interrupted, Runnable whilePreparing, List<FundPrice> prices, String... options)
      throws Exception {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2027, 1, 1));
    tx.setAmount(BigDecimal.ONE.negate());
    tx.setLabel("SHOP");
    Statement statement = new Statement();
    statement.setAccountNumber("1");
    statement.addTransaction(tx);
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(statement), prices, List.of()));
    when(openBrowsers.isClosing()).thenAnswer(invocation -> interrupted.get());
    when(filter.filterStatements(any(), any())).thenReturn(List.of(statement));

    TransactionDeduplicationService dedup = mock(TransactionDeduplicationService.class);
    when(dedup.dropKnown(any(), any(), any()))
        .thenAnswer(invocation -> {
          whilePreparing.run();
          dedupDecides.accept(invocation.getArgument(2));
          return List.of(statement);
        });
    importInto(dedup);
    runUob(options);
    return writer;
  }

  /** A real importer writing to {@link #writer}, with what it needs to import anything. */
  private void importInto(TransactionDeduplicationService dedup) throws Exception {
    when(categorizer.suggest(any())).thenReturn(suggestion);
    CategorizationService categorization = mock(CategorizationService.class);
    when(categorization.load(any(), any())).thenReturn(categorizer);

    Path vault = Files.createDirectories(directory.resolve("Test.bank8"));
    Files.writeString(vault.resolve("core.sql"), "original");
    when(writer.vault()).thenReturn(vault);
    when(writer.canImport()).thenReturn(true);
    when(writer.canImportIncome()).thenReturn(true);
    when(writer.canImportFees()).thenReturn(true);
    when(writer.canImportReinvested()).thenReturn(true);
    when(writer.importAll(any()))
        .thenAnswer(i -> {
          whenImporting.run();
          if (importFails != null) throw importFails;
          List<NewTransaction> created = i.getArgument(0);
          return LongStream.rangeClosed(1, created.size()).boxed().toList();
        });

    ReflectionTestUtils.setField(application, "transactionDeduplicationService", dedup);
    ReflectionTestUtils.setField(application, "categorizationService", categorization);
    ReflectionTestUtils.setField(
        application, "directImporter", new DirectImporter(banktivity, writer, new WriteGuard()));
  }

  private Map<KnownSite, SiteService> servicesOfMocks() {
    for (Field field : BanktivitySyncApplication.class.getDeclaredFields()) {
      if (SiteService.class.isAssignableFrom(field.getType())) {
        ReflectionTestUtils.setField(application, field.getName(), mock(field.getType()));
      }
    }
    return application.siteServices();
  }

  private void runWithUobOnly() throws Exception {
    ReflectionTestUtils.setField(
        application,
        "transactionDeduplicationService",
        mock(TransactionDeduplicationService.class));
    runUob("--import-plan=" + directory.resolve("plan.md"));
  }

  private void runUob(String... options) throws Exception {
    run("{\"uob\": {\"accounts\": [{\"id\": \"1\", \"banktivityAccount\": \"a\"}]}}", options);
  }

  /** A run with no browser: the ones "opened" are a mock. */
  private void run(String json, String... options) throws Exception {
    Path config = Files.writeString(directory.resolve("banktivity-sync.json"), json);
    when(openBrowsers.open(any())).thenReturn(driver);
    DividendService dividends = new DividendServiceImpl();
    ReflectionTestUtils.setField(application, "dividendService", dividends);
    ReflectionTestUtils.setField(
        application, "investmentPlanner", new InvestmentPlanner(dividends));
    Map<String, Object> collaborators =
        Map.of(
            "uobService", uobService,
            "ocbcService", ocbcService,
            "yahooService", yahooService,
            "greatEasternService", greatEasternService,
            "openBrowsers", openBrowsers,
            "statementsFilterService", filter,
            "banktivityService", banktivity,
            "banktivityWriter", writer,
            "configValidationService", mock(ConfigValidationService.class),
            "bitwardenService", bitwarden);
    ReflectionTestUtils.setField(application, "royalLondonService", royalLondonService);
    collaborators.forEach((name, value) -> ReflectionTestUtils.setField(application, name, value));

    List<String> args = new ArrayList<>(List.of(options));
    args.add("--json=" + config);
    args.add("--screenshots=" + directory);
    application.run(new DefaultApplicationArguments(args.toArray(String[]::new)));
  }

  @Test
  void pricesReadFromASiteAreWrittenAfterTheImport() throws Exception {
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(examplePrice()), List.of()));
    when(writer.vault()).thenReturn(directory);
    when(writer.canImport()).thenReturn(true);
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    ReflectionTestUtils.setField(
        application,
        "transactionDeduplicationService",
        mock(TransactionDeduplicationService.class));
    ReflectionTestUtils.setField(
        application, "directImporter", new DirectImporter(banktivity, writer, new WriteGuard()));

    runUob();

    verify(writer).importPrices("exgr", Map.of(LocalDate.of(2027, 1, 1), new BigDecimal("1.5")));
    assertThat(directory.resolve("pending-prices.json")).doesNotExist();
  }

  @Test
  void aDryRunWritesNoPrice() throws Exception {
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(examplePrice()), List.of()));

    runWithUobOnly();

    verify(writer, never()).importPrices(any(), any());
    assertThat(directory.resolve("pending-prices.json")).doesNotExist();
  }

  @Test
  void pricesStayPendingWhenTheRunIsInterruptedWhileTheImportIsPrepared() {
    AtomicBoolean interrupted = new AtomicBoolean();

    assertThatThrownBy(() ->
            importOneTransaction(interrupted, () -> interrupted.set(true), List.of(examplePrice())))
        .hasMessage("exit code 1");

    assertThat(new PendingPrices(directory.resolve("pending-prices.json")).load())
        .containsExactly(new PendingPrice("exgr", LocalDate.of(2027, 1, 1), new BigDecimal("1.5")));
    assertThat(directory.resolve("banktivity-imports")).doesNotExist();
  }

  /** One bank, and one site that only has prices. */
  private static final String UOB_AND_YAHOO =
      """
      {"uob": {"bitwarden": "UOB", "accounts": [{"id": "1", "banktivityAccount": "a"}]},
       "yahoo": {"funds": {"EXGR.SI": "exgr"}}}
      """;

  private Path pendingFile() {
    return directory.resolve("pending-prices.json");
  }

  private void yahooGives(FundPrice... prices) throws Exception {
    when(yahooService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(prices), List.of()));
  }

  private DirectImporter importer() {
    DirectImporter importer = mock(DirectImporter.class);
    when(importer.whyNotReady(any())).thenReturn(Optional.empty());
    ReflectionTestUtils.setField(application, "directImporter", importer);
    return importer;
  }

  @Test
  void aWrongOnlyEndsTheRunBeforeTheConfigIsRead(CapturedOutput output) {
    assertThatThrownBy(() -> run("not json", "--only=price")).hasMessage("exit code 1");

    assertThat(output).contains("--only=prices or --only=transactions");
    assertThat(output).doesNotContain("CONFIGURATION PROBLEMS");
  }

  @Test
  void aConfigProblemEndsTheRunWithExitCode1() {
    assertThatThrownBy(() -> run("not json")).hasMessage("exit code 1");

    verifyNoInteractions(bitwarden, openBrowsers);
  }

  @Test
  void openBanktivityStopsARunThatWantsTransactions() {
    DirectImporter importer = importer();
    when(importer.whyNotReady(any())).thenReturn(Optional.of("Close Banktivity first"));

    assertThatThrownBy(() -> run(UOB_AND_YAHOO)).hasMessage("exit code 1");

    verifyNoInteractions(bitwarden, openBrowsers);
  }

  @Test
  void onlyPricesNeitherChecksForTheImportNorLogsInToTheBank() throws Exception {
    yahooGives(examplePrice());
    DirectImporter importer = importer();
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));

    run(UOB_AND_YAHOO, "--only=prices", "--dedup-report=" + directory.resolve("dedup.md"));

    verify(writer).importPrices(eq("exgr"), any());
    verifyNoInteractions(importer, uobService, filter);
    verify(bitwarden, never()).checkVaultAccess();
    assertThat(directory.resolve("dedup.md")).doesNotExist();
  }

  @Test
  void onlyTransactionsLeavesThePendingPricesAlone() throws Exception {
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(), List.of()));
    DirectImporter importer = importer();
    when(importer.run(any(), any(), any(), any(), any())).thenReturn(new DirectImporter.Result());
    ReflectionTestUtils.setField(
        application,
        "transactionDeduplicationService",
        mock(TransactionDeduplicationService.class));
    Files.writeString(pendingFile(), "{not json");

    run(UOB_AND_YAHOO, "--only=transactions");

    verify(importer).run(any(), any(), any(), any(), any());
    verifyNoInteractions(yahooService, writer);
    assertThat(pendingFile()).hasContent("{not json");
  }

  @Test
  void pendingPricesAreWrittenEvenWhenEverySiteFails(CapturedOutput output) throws Exception {
    when(yahooService.download(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("down"));
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    new PendingPrices(pendingFile())
        .save(List.of(new PendingPrice("exgr", LocalDate.of(2026, 12, 30), BigDecimal.ONE)));

    assertThatThrownBy(() -> run(UOB_AND_YAHOO, "--only=prices")).hasMessage("exit code 1");

    verify(writer).importPrices("exgr", Map.of(LocalDate.of(2026, 12, 30), BigDecimal.ONE));
    assertThat(pendingFile()).doesNotExist();
    assertThat(output).contains("yahoo: down", "Prices: 1 imported");
  }

  @Test
  void pricesAreWrittenWhenTheImportFails(CapturedOutput output) throws Exception {
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    Runnable failing =
        () -> {
          throw new IllegalStateException("the import could not be prepared");
        };

    assertThatThrownBy(
            () -> importOneTransaction(new AtomicBoolean(), failing, List.of(examplePrice())))
        .hasMessage("exit code 1");

    verify(writer, never()).importAll(any());
    verify(writer).importPrices(eq("exgr"), any());
    assertThat(output)
        .contains("Transactions: the import could not be prepared", "Prices: 1 imported");
  }

  @Test
  void aProblemAtOneSiteOrAPendingPriceIsNoFailure(CapturedOutput output) throws Exception {
    when(yahooService.download(any(), any(), any(), any()))
        .thenReturn(
            new SiteResult(List.of(), List.of(examplePrice()), List.of("no price for [X.SI]")));
    when(writer.importPrices(any(), any())).thenThrow(new BanktivityException("refused"));

    run(UOB_AND_YAHOO, "--only=prices");

    assertThat(output).contains("yahoo: no price for [X.SI]", "1 pending");
    assertThat(pendingFile()).exists();
  }

  @Test
  void aDryRunShowsThePricesAndLeavesThePendingFileAlone() throws Exception {
    FundPrice other = new FundPrice("othr", "Other Fund", BigDecimal.TWO, LocalDate.of(2027, 1, 1));
    FundPrice conflicting =
        new FundPrice("othr", "Other Fund", BigDecimal.TEN, LocalDate.of(2027, 1, 1));
    yahooGives(examplePrice(), other, conflicting);
    Files.writeString(pendingFile(), "{not json");

    run(
        UOB_AND_YAHOO,
        "--only=prices",
        "--import-plan=" + directory.resolve("plan.md"),
        "--dedup-report=" + directory.resolve("dedup.md"));

    assertThat(Files.readString(directory.resolve("plan.md")))
        .contains("| exgr | 2027-01-01 | - | 1.5 |")
        .contains("Two different prices for [othr] on 2027-01-01")
        .doesNotContain("| othr |");
    assertThat(directory.resolve("dedup.md")).doesNotExist();
    assertThat(pendingFile()).hasContent("{not json");
    verifyNoInteractions(writer);
  }

  @Test
  void aDryRunFailsWhenBanktivityCannotBeReadForThePlan() throws Exception {
    when(banktivity.accountNames()).thenThrow(new BanktivityException("no access"));

    assertThatThrownBy(this::dryRunOfOneTransaction).hasMessage("exit code 1");

    assertThat(Files.readString(directory.resolve("plan.md"))).contains("no access");
  }

  @Test
  void aDryRunFailsWhenAnAccountsTransactionsCannotBeRead() throws Exception {
    dedupDecides = report -> report.section("1", DedupReport.Mode.BANKTIVITY_UNREADABLE, "a");

    assertThatThrownBy(this::dryRunOfOneTransaction).hasMessage("exit code 1");

    assertThat(Files.readString(directory.resolve("plan.md")))
        .contains("[a] could not be read in Banktivity");
  }

  private void dryRunOfOneTransaction() throws Exception {
    importOneTransaction(
        new AtomicBoolean(), () -> {}, List.of(), "--import-plan=" + directory.resolve("plan.md"));
  }

  @Test
  void aBrowserThatCannotBeClosedLosesNothing(CapturedOutput output) throws Exception {
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    doThrow(new IllegalStateException("no answer")).when(openBrowsers).close(any());

    importOneTransaction(new AtomicBoolean(), () -> {}, List.of(examplePrice()));

    verify(writer).importAll(any());
    verify(writer).importPrices(eq("exgr"), any());
    assertThat(output).contains("Could not close the browser of [uob]");
  }

  @Test
  void aFailedCleanupLosesNothing(CapturedOutput output) throws Exception {
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    cleanupFails = true;

    importOneTransaction(new AtomicBoolean(), () -> {}, List.of(examplePrice()));

    verify(writer).importAll(any());
    verify(writer).importPrices(eq("exgr"), any());
    assertThat(output).contains("Could not delete");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--undo-import --import-plan=plan.md --dedup-report=dedup.md",
        "--undo-import --import-plan",
        "--undo-import --only=prices",
        "--undo-import --only",
        "--undo-import --rules-report=rules.md",
        "--rules-report=rules.md --only=transactions",
        "--rules-report=rules.md --only=price"
      })
  void optionsThatCannotBeCombinedEndTheRun(String options, CapturedOutput output) {
    failOnAnyImporterCall();

    assertThatThrownBy(() -> run(UOB_AND_YAHOO, options.split(" "))).hasMessage("exit code 1");

    assertThat(output).contains("can't be combined", "Nothing was done");
    verifyNoInteractions(banktivity, writer, bitwarden, openBrowsers);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--dry-run",
        "--dry-run=true",
        "--undo-import --dry-run",
        "--dry-run=true --undo-import",
        "--dry-runn",
        "--undo-import --dry-runn",
        "-dry-run",
        "--undo-import -dry-run",
        "--undo-import prices",
        "--undo-import --only prices",
        "--undo-import=false",
        "--json",
        "--logging.file.name=run.log",
        "--spring.config.location=elsewhere",
        "--=hunter2",
        "--browser=hunter2",
        "--days=hunter2",
        "--date=hunter2",
        "--json=a.json --json=hunter2"
      })
  void aRefusedArgumentEndsTheProgramBeforeSpringStarts(String options, CapturedOutput output) {
    int code =
        BanktivitySyncApplication.start(
            options.split(" "), args -> fail("The program was started"));

    assertThat(code).isEqualTo(1);
    assertThat(output).containsOnlyOnce("Nothing was done: ");
    assertThat(output).doesNotContain("hunter2", "Exception", "\tat ");
  }

  @Test
  void theProgramStartsWithItsArguments() {
    List<String> started = new ArrayList<>();
    String[] options = {"--json=a folder/config.json", "--only=prices", "--headed"};

    int code = BanktivitySyncApplication.start(options, args -> started.addAll(List.of(args)));

    assertThat(code).isZero();
    assertThat(started).containsExactly(options);
  }

  @Test
  void pricesThatCannotBeKeptBeforeTheImportAreStillWritten(CapturedOutput output)
      throws Exception {
    when(writer.importPrices(any(), any())).thenReturn(new ImportResult(1, 0, 0));
    Path imports = Files.createDirectories(directory.resolve("elsewhere"));
    beforeKeeping = () -> directory.toFile().setWritable(false);

    try {
      importOneTransaction(
          new AtomicBoolean(), () -> {}, List.of(examplePrice()), "--import-backups=" + imports);
    } finally {
      directory.toFile().setWritable(true);
    }

    assertThat(output).contains("could not write pending prices");
    verify(writer).importAll(any());
    verify(writer).importPrices(eq("exgr"), any());
    assertThat(output).contains("Transactions: 1 created, 0 failed", "Prices: 1 imported");
  }

  /** Duplicate detection confirms one entry and has a doubt about another. */
  private void confirmOneEntry() {
    LocalDate day = LocalDate.of(2027, 1, 2);
    Transaction download = new Transaction();
    download.setDate(day);
    download.setAmount(new BigDecimal("-50.00"));
    download.setLabel("ECH LOAN 1");
    BanktivityEntry entry =
        new BanktivityEntry(day.plusDays(1), new BigDecimal("-50.00"), "loan", null, 7, false);
    dedupDecides =
        report -> {
          report.confirmed(new DedupReport.Confirmed("a", entry, download));
          report.unsure(8, "2027-01-04 -9.00 coffee (a): another one nearby has the same amount");
        };
  }

  @Test
  void anEntryTheBankConfirmsIsMarked(CapturedOutput output) throws Exception {
    when(writer.canMatch()).thenReturn(true);
    confirmOneEntry();

    importOneTransaction(new AtomicBoolean());

    verify(writer).match(7, new BigDecimal("-50.00"), LocalDate.of(2027, 1, 2), "ECH LOAN 1");
    assertThat(output)
        .contains(
            "Transactions: 1 created, 1 matched, 0 failed",
            "Left uncleared, to check by hand: 2027-01-04 -9.00 coffee");
  }

  @Test
  void aRefusedEntryFailsTheRun(CapturedOutput output) {
    when(writer.canMatch()).thenReturn(true);
    doThrow(new BanktivityException("Nothing was matched, because of line item 7: It is cleared"))
        .when(writer)
        .match(anyLong(), any(), any(), any());
    confirmOneEntry();

    assertThatThrownBy(() -> importOneTransaction(new AtomicBoolean())).hasMessage("exit code 1");

    assertThat(output)
        .contains("Transactions: 1 created, 1 failed", "Not imported: 2027-01-03 -50.00 loan (a)");
  }

  @Test
  void aDryRunOnlyListsTheEntriesTheBankConfirms() throws Exception {
    when(writer.canMatch()).thenReturn(true);
    confirmOneEntry();
    Path plan = directory.resolve("plan.md");

    importOneTransaction(new AtomicBoolean(), () -> {}, List.of(), "--import-plan=" + plan);

    verify(writer, never()).match(anyLong(), any(), any(), any());
    assertThat(Files.readString(plan))
        .contains(
            "| 2027-01-03 | -50.00 | a | loan | 2027-01-02 | ECH LOAN 1 |",
            "## Left uncleared, to check by hand");
  }

  private void failOnAnyImporterCall() {
    ReflectionTestUtils.setField(
        application,
        "directImporter",
        mock(
            DirectImporter.class,
            invocation -> fail("The importer was called: " + invocation.getMethod().getName())));
  }

  @Test
  void anUndoThatStoppedEndsWithExitCode1(CapturedOutput output) throws Exception {
    DirectImporter importer = importer();
    when(importer.undoLast(any())).thenReturn(new DirectImporter.Undo(List.of("stopped"), false));

    assertThatThrownBy(() -> run(UOB_AND_YAHOO, "--undo-import")).hasMessage("exit code 1");

    assertThat(output).contains("stopped");
  }

  @Test
  void anUndoWithNothingToUndoIsNoFailure() throws Exception {
    DirectImporter importer = importer();
    when(importer.undoLast(any())).thenReturn(new DirectImporter.Undo(List.of("nothing"), true));

    run(UOB_AND_YAHOO, "--undo-import");

    verify(importer).undoLast(any());
  }

  @Test
  void theSummaryIsShownWhenThePlanCannotBeWritten(CapturedOutput output) throws Exception {
    yahooGives(examplePrice());

    // a folder, not a file
    assertThatThrownBy(() -> run(UOB_AND_YAHOO, "--only=prices", "--import-plan=" + directory))
        .hasMessage("exit code 1");

    assertThat(output).contains("Summary", "Problem: The import plan could not be written");
  }

  @Test
  void aPendingFileThatCannotBeUpdatedEndsWithExitCode1(CapturedOutput output) throws Exception {
    yahooGives(examplePrice());
    when(writer.importPrices(any(), any()))
        .thenAnswer(invocation -> {
          directory.toFile().setWritable(false);
          return new ImportResult(1, 0, 0);
        });

    try {
      assertThatThrownBy(() -> run(UOB_AND_YAHOO, "--only=prices")).hasMessage("exit code 1");
    } finally {
      directory.toFile().setWritable(true);
    }

    assertThat(output).contains("Prices: 1 imported", "Problem: could not write pending prices");
  }

  @ParameterizedTest
  @ValueSource(strings = {"--rules-since=yesterday", "--rules-since=2027-13-01"})
  void optionMistakesAreFoundBeforeTheCredentialsAreRead(String option, CapturedOutput output) {
    importer();

    assertThatThrownBy(() -> run(UOB_AND_YAHOO, option)).hasMessage("exit code 1");

    assertThat(output).contains(option.replaceAll("=.*", "") + " needs");
    verifyNoInteractions(bitwarden, openBrowsers);
  }

  private static final String REVOLUT_HEADER =
      "Date;Reference;Paid Out (GBP);Paid In (GBP);Exchange Out;Exchange In;Balance;Category\n";

  private Path revolutFile(String name, String lines) throws Exception {
    Path folder = Files.createDirectories(directory.resolve("revolut"));
    return Files.writeString(folder.resolve(name), REVOLUT_HEADER + lines);
  }

  /** A run that reads real files, where duplicate detection finds everything new. */
  private void runRevolut(String... options) throws Exception {
    RevolutServiceImpl revolut = new RevolutServiceImpl();
    ReflectionTestUtils.setField(
        revolut, "revolutCSVConversionService", new RevolutCSVConversionServiceImpl());
    ReflectionTestUtils.setField(application, "revolutService", revolut);
    when(filter.filterStatements(any(), any()))
        .thenAnswer(i ->
            new StatementsFilterServiceImpl().filterStatements(i.getArgument(0), i.getArgument(1)));
    TransactionDeduplicationService dedup = mock(TransactionDeduplicationService.class);
    when(dedup.dropKnown(any(), any(), any()))
        .thenAnswer(i -> {
          dedupDecides.accept(i.getArgument(2));
          return i.getArgument(0);
        });
    importInto(dedup);
    run(
        """
        {"revolut": {"statementsDirectory": "%s",
                     "accounts": [{"id": "revolut-gbp", "banktivityAccount": "a"}]},
         "uob": {"accounts": [%s]}}
        """
            .formatted(directory.resolve("revolut"), uobAccount),
        options);
  }

  private static final String COFFEE = "01 March 2024;COFFEE;3.50;;;;100;Food\n";

  @Test
  void aStatementDownloadedByHandIsDeletedOnceImported() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);
    Path notConfigured = revolutFile("Revolut-EUR-Statement-Mar.csv", COFFEE);

    runRevolut();

    verify(writer).importAll(any());
    assertThat(file).doesNotExist();
    assertThat(notConfigured).exists();
  }

  @Test
  void aStatementWithNothingNewIsDeletedToo() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", "");

    runRevolut();

    verify(writer, never()).importAll(any());
    assertThat(file).doesNotExist();
  }

  @Test
  void aDryRunKeepsTheStatementsDownloadedByHand() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);

    runRevolut("--import-plan=" + directory.resolve("plan.md"));

    assertThat(Files.readString(directory.resolve("plan.md"))).contains("COFFEE");
    assertThat(file).hasContent(REVOLUT_HEADER + COFFEE);
  }

  @Test
  void aStatementThatCannotBeParsedIsKeptAndTheOthersAreImported(CapturedOutput output)
      throws Exception {
    Path broken = revolutFile("Revolut-GBP-Statement-Feb.csv", "yesterday;TEA;2;;;;100;Food\n");
    Path good = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);

    runRevolut();

    verify(writer).importAll(any());
    assertThat(broken).exists();
    assertThat(good).doesNotExist();
    assertThat(output).contains("Problem: revolut: [Revolut-GBP-Statement-Feb.csv]");
  }

  @ParameterizedTest
  @ValueSource(strings = {"timed out", "[invalid_input] Nothing was imported, because of it"})
  void aFailedImportKeepsTheStatementsDownloadedByHand(String failure) throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);
    importFails = new BanktivityException(failure);

    assertThatThrownBy(this::runRevolut).hasMessage("exit code 1");

    assertThat(file).hasContent(REVOLUT_HEADER + COFFEE);
  }

  @Test
  void anAccountThatCannotBeReadKeepsTheStatementsDownloadedByHand() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);
    dedupDecides =
        report -> report.section("revolut-gbp", DedupReport.Mode.BANKTIVITY_UNREADABLE, "a");

    assertThatThrownBy(this::runRevolut).hasMessage("exit code 1");

    assertThat(file).exists();
  }

  @Test
  void anInterruptedRunKeepsTheStatementsDownloadedByHand() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);
    AtomicBoolean interrupted = new AtomicBoolean();
    when(openBrowsers.isClosing()).thenAnswer(i -> interrupted.get());
    whenImporting = () -> interrupted.set(true);

    assertThatThrownBy(this::runRevolut).hasMessage("exit code 1");

    verify(writer).importAll(any());
    assertThat(file).exists();
  }

  @Test
  void aRunForPricesOnlyKeepsTheStatementsDownloadedByHand() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);

    runRevolut("--only=prices");

    assertThat(file).exists();
  }

  @Test
  void aStatementWithTransactionsBeforeTheAskedDateIsKept() throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);

    runRevolut("--date=2024-03-02");

    assertThat(file).exists();
  }

  @Test
  void aStatementWithATransferLeftForLaterIsKept() throws Exception {
    suggestion = new ImportSuggestion("transfer", null, null, true, "rule", List.of());
    String today =
        LocalDate.now().format(DateTimeFormatter.ofPattern("dd MMMM yyyy", Locale.ENGLISH));
    Path waiting =
        revolutFile("Revolut-GBP-Statement-Mar.csv", today + ";TO SAVINGS;50;;;;100;Transfers\n");
    when(uobService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(), List.of()));
    // a transfer only waits for an account that is downloaded too
    uobAccount = "{\"id\": \"1\", \"banktivityAccount\": \"b\"}";

    runRevolut();

    verify(writer, never()).importAll(any());
    assertThat(waiting).exists();
  }

  @Test
  void aStatementThatCannotBeDeletedIsOnlyAWarning(CapturedOutput output) throws Exception {
    Path file = revolutFile("Revolut-GBP-Statement-Mar.csv", COFFEE);
    file.getParent().toFile().setWritable(false);

    try {
      runRevolut();
    } finally {
      file.getParent().toFile().setWritable(true);
    }

    assertThat(output).contains("Could not delete [" + file);
  }

  private static final String POLICY = "0123456789";
  private static final String CREDIT_TEXT = "GIRO 0123456789 GREAT EASTERN LIFE";
  private static final String OCBC =
      """
      "ocbc": {"accounts": [
          {"id": "360 Account", "type": "debit", "banktivityAccount": "ocbc savings"}]}
      """;
  private static final String UOB =
      """
      "uob": {"accounts": [{"id": "1", "banktivityAccount": "uob current"}]}
      """;
  private static final String GREAT_EASTERN =
      """
      "great eastern": {"accounts": [
          {"id": "0123456789", "type": "investment", "banktivityAccount": "life insurance",
           "funds": {"GreatLink Sample Income Fund": "glsif"}}]}
      """;

  private static final String ROYAL_LONDON =
      """
      "royal london": {"accounts": [
          {"id": "9876543210", "type": "investment", "banktivityAccount": "pension",
           "funds": {"Example Workplace Growth": "exgr"},
           "transactionFunds": {"Example Growth": "exgr"}}]}
      """;

  private final LocalDate credited = LocalDate.now().minusDays(1);
  private final PolicyDividend dividend =
      new PolicyDividend(
          POLICY,
          "life insurance",
          "glsif",
          new BigDecimal("50.25"),
          "SGD",
          credited.minusDays(10));

  /** What duplicate detection finds in Banktivity. */
  private final List<Transaction> known = new ArrayList<>();

  private Transaction transaction(String amount, String label) {
    Transaction tx = new Transaction();
    tx.setDate(credited);
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel(label);
    return tx;
  }

  private static Statement debit(String account, Transaction... transactions) {
    Statement statement = new Statement();
    statement.setAccountNumber(account);
    statement.setAccountType(Statement.DEBIT_ACCOUNT);
    statement.setCurrency("SGD");
    List.of(transactions).forEach(statement::addTransaction);
    return statement;
  }

  private static void gives(SiteService service, Statement... statements) throws Exception {
    when(service.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(statements), List.of(), List.of()));
  }

  private static void fails(SiteService service) throws Exception {
    when(service.download(any(), any(), any(), any())).thenThrow(new IOException("down"));
  }

  private void greatEasternGives(PolicyDividend... dividends) throws Exception {
    when(greatEasternService.download(any(), any(), any(), any()))
        .thenReturn(new SiteResult(List.of(), List.of(), List.of(dividends), List.of()));
  }

  /** A run without prices of the sites, with the real filter, matching and importer. */
  private void runSites(List<String> sites, String... options) throws Exception {
    when(filter.filterStatements(any(), any()))
        .thenAnswer(i ->
            new StatementsFilterServiceImpl().filterStatements(i.getArgument(0), i.getArgument(1)));
    TransactionDeduplicationService dedup = mock(TransactionDeduplicationService.class);
    when(dedup.dropKnown(any(), any(), any()))
        .thenAnswer(i -> {
          dedupDecides.accept(i.getArgument(2));
          List<Statement> statements = i.getArgument(0);
          statements.forEach(
              s -> s.getTransactions().removeIf(tx -> known.stream().anyMatch(k -> k == tx)));
          return statements;
        });
    when(banktivity.categories())
        .thenReturn(
            List.of(
                new Category(9, "Investment Income", "Investment Income", "I", "income"),
                new Category(12, "Fees", "Fees", "F", "expense")));
    importInto(dedup);
    List<String> all = new ArrayList<>(List.of(options));
    all.add("--only=transactions");
    // without looking for the installed Chrome
    all.add("--headed");
    run("{" + String.join(",", sites) + "}", all.toArray(String[]::new));
  }

  private String planOf(String... sites) throws Exception {
    Path file = directory.resolve("plan.md");
    runSites(List.of(sites), "--import-plan=" + file);
    return Files.readString(file);
  }

  private List<NewTransaction> created() {
    ArgumentCaptor<List<NewTransaction>> created = ArgumentCaptor.captor();
    verify(writer).importAll(created.capture());
    return created.getValue();
  }

  private Statement withSource(Statement statement) throws IOException {
    statement.setSource(Files.writeString(directory.resolve("statement.csv"), "downloaded"));
    return statement;
  }

  @Test
  void aMatchedCreditIsCreatedOnceWithoutTheRules(CapturedOutput output) throws Exception {
    Statement statement =
        withSource(
            debit("360 Account", transaction("50.25", CREDIT_TEXT), transaction("-1", "SHOP")));
    gives(ocbcService, statement);
    greatEasternGives(dividend);

    runSites(List.of(OCBC, GREAT_EASTERN));

    var fund = new NewTransaction.Security("glsif", null, null, null, new BigDecimal("50.25"));
    assertThat(created())
        .hasSize(2)
        .filteredOn(tx -> !tx.title().equals("shop"))
        .containsExactly(
            new NewTransaction(
                credited,
                "Dividend glsif",
                9L,
                List.of(
                    new NewTransaction.Line("ocbc savings", new BigDecimal("50.25"), CREDIT_TEXT),
                    new NewTransaction.Line("life insurance", BigDecimal.ZERO, null, fund))));
    verify(categorizer).suggest("SHOP");
    verify(categorizer, never()).suggest(CREDIT_TEXT);
    assertThat(statement.getSource()).doesNotExist();
    assertThat(output)
        .contains("Transactions: 2 created, 0 failed")
        .doesNotContain("Not created", "Dividend expected", "  Dividends: ", POLICY);
  }

  @Test
  void anUnclearCreditIsNotedAndKeepsItsFileWithoutFailing(CapturedOutput output) throws Exception {
    Statement statement =
        withSource(
            debit("360 Account", transaction("50.26", CREDIT_TEXT), transaction("-1", "SHOP")));
    gives(ocbcService, statement);
    greatEasternGives(dividend);

    runSites(List.of(OCBC, GREAT_EASTERN));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("shop");
    verify(categorizer, never()).suggest(CREDIT_TEXT);
    assertThat(statement.getSource()).exists();
    assertThat(output)
        .contains("Not created in [ocbc savings]: " + credited + " 50.26")
        .contains("  Dividends: 1 credit not created, to check by hand")
        .doesNotContain("Problem:", POLICY);
  }

  @Test
  void aDryRunListsUnclearCreditsAndExpectedDividends(CapturedOutput output) throws Exception {
    gives(
        ocbcService,
        debit("360 Account", transaction("50.26", CREDIT_TEXT), transaction("12.34", CREDIT_TEXT)));
    greatEasternGives(dividend);

    String plan = planOf(OCBC, GREAT_EASTERN);

    assertThat(plan)
        .contains("## Not created, to check by hand: ocbc savings\n\n- " + credited + " 50.26")
        .contains("## Dividends expected\n\n- " + dividend.paid() + " 50.25 SGD of [glsif]")
        .doesNotContain("Investment entries", POLICY);
    assertThat(output)
        .contains("  Dividends: 2 credits not created, to check by hand")
        .doesNotContain(POLICY);
  }

  @Test
  void aCreditBanktivityHasIsNeitherCreatedNorNotedNorExpected() throws Exception {
    Transaction credit = transaction("50.25", CREDIT_TEXT);
    known.add(credit);
    gives(ocbcService, debit("360 Account", credit));
    greatEasternGives(dividend);

    assertThat(planOf(OCBC, GREAT_EASTERN))
        .contains("| ocbc savings | 0 | 0 | 0 |")
        .doesNotContain("Investment entries", "Not created", "Dividends expected");
  }

  @Test
  void creditsAreUnclearWhenGreatEasternFails(CapturedOutput output) throws Exception {
    gives(
        ocbcService,
        debit("360 Account", transaction("50.25", CREDIT_TEXT), transaction("-1", "SHOP")));
    fails(greatEasternService);

    runSites(List.of(OCBC, GREAT_EASTERN));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("shop");
    assertThat(output).contains("great eastern: down", "Not created in [ocbc savings]: ");
  }

  /** The bank that answered says nothing about the one that pays the dividends. */
  @Test
  void noDividendIsExpectedWhenOneOfTheBanksFails() throws Exception {
    gives(uobService, debit("1"));
    fails(ocbcService);
    greatEasternGives(dividend);

    assertThat(planOf(OCBC, UOB, GREAT_EASTERN)).doesNotContain("Dividends expected");
  }

  @Test
  void aDividendIsExpectedWhenEveryBankAnswers() throws Exception {
    gives(uobService, debit("1"));
    gives(ocbcService, debit("360 Account"));
    greatEasternGives(dividend);

    assertThat(planOf(OCBC, UOB, GREAT_EASTERN)).contains("## Dividends expected");
  }

  @Test
  void aCreditInAnAccountThatCannotBeReadIsLeftAlone() throws Exception {
    gives(ocbcService, debit("360 Account", transaction("50.25", CREDIT_TEXT)));
    greatEasternGives(dividend);
    dedupDecides =
        report ->
            report.section("360 Account", DedupReport.Mode.BANKTIVITY_UNREADABLE, "ocbc savings");

    assertThatThrownBy(() -> planOf(OCBC, GREAT_EASTERN)).hasMessage("exit code 1");

    assertThat(Files.readString(directory.resolve("plan.md")))
        .contains("[ocbc savings] could not be read in Banktivity")
        .doesNotContain("Dividend glsif", "Not created");
  }

  @Test
  void aDividendEnteredByHandIsNotCreatedAgain(CapturedOutput output) throws Exception {
    Statement statement = withSource(debit("360 Account", transaction("50.25", CREDIT_TEXT)));
    gives(ocbcService, statement);
    greatEasternGives(dividend);
    // as far back as an entry may be
    when(banktivity.lines("ocbc savings", credited.minusDays(26)))
        .thenReturn(
            List.of(
                new BanktivityLine(
                    dividend.paid(),
                    new BigDecimal("50.25"),
                    "Dividend glsif",
                    List.of("life insurance", "Investment Income"),
                    null)));

    runSites(List.of(OCBC, GREAT_EASTERN));

    verify(writer, never()).importAll(any());
    verify(categorizer, never()).suggest(CREDIT_TEXT);
    assertThat(statement.getSource()).doesNotExist();
    assertThat(output)
        .contains("Already in Banktivity [ocbc savings], entered by hand")
        .doesNotContain("Not created", "Dividend expected", POLICY);
  }

  @Test
  void aDividendThatMayBeInBanktivityIsNotCreated(CapturedOutput output) throws Exception {
    Transaction credit = transaction("50.25", CREDIT_TEXT);
    Statement statement = withSource(debit("360 Account", credit));
    gives(ocbcService, statement);
    greatEasternGives(dividend);
    dedupDecides =
        report ->
            report
                .section("360 Account", DedupReport.Mode.BANKTIVITY, "ocbc savings")
                .created(credit, credited.minusDays(1), "same amount: \"GE " + POLICY + "\"");

    runSites(List.of(OCBC, GREAT_EASTERN));

    verify(writer, never()).importAll(any());
    assertThat(statement.getSource()).exists();
    assertThat(output)
        .contains("maybe already in Banktivity: same amount on " + credited.minusDays(1))
        .doesNotContain("Problem:", POLICY);
  }

  @Test
  void withoutAPolicysAccountItsCreditsGoThroughTheRules() throws Exception {
    gives(ocbcService, debit("360 Account", transaction("50.25", CREDIT_TEXT)));
    String pricesOnly = GREAT_EASTERN.replace("\"banktivityAccount\": \"life insurance\",", "");
    assertThat(pricesOnly).isNotEqualTo(GREAT_EASTERN);

    runSites(List.of(OCBC, pricesOnly));

    verify(categorizer).suggest(CREDIT_TEXT);
    // without policies, only as far as a transfer's other side may be
    verify(banktivity).lines("ocbc savings", credited.minusDays(3));
    assertThat(created()).extracting(NewTransaction::title).containsExactly("shop");
  }

  @Test
  void aDisabledGreatEasternsCreditsAreHeldAndNotCreated(CapturedOutput output) throws Exception {
    gives(
        ocbcService,
        debit("360 Account", transaction("50.25", CREDIT_TEXT), transaction("-1", "SHOP")));
    String disabled = GREAT_EASTERN.replace("{\"accounts\"", "{\"enabled\": false, \"accounts\"");
    assertThat(disabled).isNotEqualTo(GREAT_EASTERN);

    runSites(List.of(OCBC, disabled));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("shop");
    verify(categorizer, never()).suggest(CREDIT_TEXT);
    verifyNoInteractions(greatEasternService);
    verify(bitwarden, never()).resolveCredentials(argThat(s -> s.getName().contains("great")));
    // nothing can be created for it
    verify(writer, never()).canImportIncome();
    assertThat(output)
        .contains("Not created in [ocbc savings]: " + credited + " 50.25")
        .contains("  Dividends: 1 credit not created, to check by hand")
        .doesNotContain(POLICY);
  }

  @Test
  void onlyARunWithAPolicysAccountNeedsTheSupportForDividends() throws Exception {
    DirectImporter importer = importer();
    when(importer.whyNotReady(any())).thenReturn(Optional.of("not ready"));

    assertThatThrownBy(() -> run("{" + OCBC + "," + GREAT_EASTERN + "}")).hasMessage("exit code 1");
    verify(importer).whyNotReady(Set.of(KnownSite.GREAT_EASTERN));
    assertThatThrownBy(() -> run("{" + OCBC + "}")).hasMessage("exit code 1");
    verify(importer).whyNotReady(Set.of());

    verifyNoInteractions(bitwarden, openBrowsers);
  }

  private PolicyTrade trade(Kind kind, LocalDate date, String units, String amount) {
    String type = kind == Kind.FEE ? "Policy Fee" : "Net Investment Premium";
    return new PolicyTrade(
        "life insurance",
        kind,
        type,
        "glsif",
        date,
        new BigDecimal(units),
        new BigDecimal("1.25"),
        new BigDecimal(amount),
        5);
  }

  private final PolicyTrade purchase = trade(Kind.PURCHASE, credited, "1600", "2000.00");
  private final PolicyTrade fee = trade(Kind.FEE, credited.minusDays(2), "40", "50.00");

  private void greatEasternGivesTrades(Map<String, List<String>> toCheck, PolicyTrade... trades)
      throws Exception {
    when(greatEasternService.download(any(), any(), any(), any()))
        .thenReturn(
            new SiteResult(List.of(), List.of(), List.of(), List.of(trades), toCheck, List.of()));
  }

  @Test
  void purchasesAndFeesAreCreatedWithABanksTransactions(CapturedOutput output) throws Exception {
    gives(ocbcService, debit("360 Account", transaction("-1", "SHOP")));
    greatEasternGivesTrades(Map.of(), purchase, fee);

    runSites(List.of(OCBC, GREAT_EASTERN));

    assertThat(created())
        .extracting(NewTransaction::title, NewTransaction::categoryId)
        .containsExactlyInAnyOrder(
            tuple("shop", null), tuple("Buy glsif", null), tuple("Policy fee glsif", 12L));
    // once, from the oldest date an entry may have
    verify(banktivity).trades("life insurance", fee.date().minusDays(5));
    assertThat(output)
        .contains("Transactions: 3 created, 0 failed")
        .doesNotContain("Policy transactions:");
  }

  @Test
  void purchasesAndFeesDoNotNeedABank(CapturedOutput output) throws Exception {
    greatEasternGivesTrades(Map.of(), purchase, fee);

    runSites(List.of(GREAT_EASTERN));

    assertThat(created())
        .extracting(NewTransaction::title)
        .containsExactly("Policy fee glsif", "Buy glsif");
    assertThat(output).doesNotContain("Nothing to import");
  }

  @Test
  void purchasesAreCreatedWhenTheBankFails() throws Exception {
    fails(ocbcService);
    greatEasternGivesTrades(Map.of(), purchase);

    runSites(List.of(OCBC, GREAT_EASTERN));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("Buy glsif");
  }

  @Test
  void whatBanktivityHasIsNotCreatedAgain() throws Exception {
    greatEasternGivesTrades(Map.of(), purchase, fee);
    when(banktivity.trades(eq("life insurance"), any()))
        .thenReturn(
            List.of(
                new BanktivityTrade(
                    credited, "GLSIF", new BigDecimal("1600"), new BigDecimal("-2000")),
                new BanktivityTrade(
                    credited, "GLSIF", new BigDecimal("-40"), new BigDecimal("50"))));

    runSites(List.of(GREAT_EASTERN));

    verify(writer, never()).importAll(any());
  }

  @Test
  void aDryRunListsPurchasesFeesAndRowsToCheck() throws Exception {
    greatEasternGivesTrades(
        Map.of("life insurance", List.of("2027-01-01 Fund Switch of [glsif]")), purchase, fee);

    assertThat(planOf(GREAT_EASTERN))
        .contains("| life insurance | Buy glsif |", "| life insurance | Policy fee glsif |")
        .contains(
            "## Not created, to check by hand: life insurance\n\n"
                + "- 2027-01-01 Fund Switch of [glsif]");
    verify(writer, never()).importAll(any());
  }

  @Test
  void theSummaryCountsThePurchasesAndFeesNotCreated(CapturedOutput output) throws Exception {
    greatEasternGivesTrades(
        Map.of("life insurance", List.of("2027-01-01 Fund Switch of [glsif]")), purchase, fee);
    when(banktivity.trades(eq("life insurance"), any()))
        .thenReturn(
            List.of(
                new BanktivityTrade(
                    credited, "GLSIF", new BigDecimal("1600"), new BigDecimal("-2001"))));

    runSites(List.of(GREAT_EASTERN));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("Policy fee glsif");
    assertThat(output).contains("  Policy transactions: 2 not created, to check by hand");
  }

  @Test
  void aRowBeforeTheAskedDateIsLeftOut() throws Exception {
    greatEasternGivesTrades(Map.of(), purchase, fee);

    runSites(List.of(GREAT_EASTERN), "--date=" + credited);

    assertThat(created()).extracting(NewTransaction::title).containsExactly("Buy glsif");
  }

  @Test
  void noPurchaseIsCreatedWhenBanktivitysAreUnknown(CapturedOutput output) throws Exception {
    gives(ocbcService, debit("360 Account", transaction("-1", "SHOP")));
    greatEasternGivesTrades(Map.of(), purchase, fee);
    when(banktivity.trades(any(), any())).thenThrow(new BanktivityException("locked", null));

    assertThatThrownBy(() -> runSites(List.of(OCBC, GREAT_EASTERN))).hasMessage("exit code 1");

    assertThat(created()).extracting(NewTransaction::title).containsExactly("shop");
    assertThat(output)
        .containsOnlyOnce("Problem: [life insurance] could not be read in Banktivity");
  }

  @Test
  void withoutAPolicysAccountNoTradeIsRead() throws Exception {
    gives(ocbcService, debit("360 Account", transaction("-1", "SHOP")));

    runSites(List.of(OCBC));

    verify(banktivity, never()).trades(any(), any());
    verify(writer, never()).canImportFees();
  }

  private PolicyTrade reinvested() {
    return new PolicyTrade(
        "pension",
        Kind.REINVESTED_DIVIDEND,
        "Regular AMC",
        "exgr",
        credited,
        new BigDecimal("25"),
        new BigDecimal("1.2"),
        new BigDecimal("30.00"),
        5);
  }

  private void royalLondonGives(List<String> problems, PolicyTrade... trades) throws Exception {
    when(royalLondonService.download(any(), any(), any(), any()))
        .thenReturn(
            new SiteResult(List.of(), List.of(), List.of(), List.of(trades), Map.of(), problems));
  }

  @Test
  void reinvestedDividendsNeedNeitherABankNorGreatEastern(CapturedOutput output) throws Exception {
    royalLondonGives(List.of(), reinvested());

    runSites(List.of(ROYAL_LONDON));

    assertThat(created())
        .extracting(NewTransaction::title, NewTransaction::categoryId)
        .containsExactly(tuple("Dividend exgr", 9L));
    verify(writer, never()).canImportFees();
    assertThat(output).doesNotContain("Nothing to import", "9876543210");
  }

  @Test
  void aReinvestedDividendIsCreatedOnce() throws Exception {
    royalLondonGives(List.of(), reinvested());
    when(banktivity.trades(eq("pension"), any()))
        .thenReturn(
            List.of(
                new BanktivityTrade(
                    credited, "EXGR", new BigDecimal("25"), new BigDecimal("-30"))));

    runSites(List.of(ROYAL_LONDON));

    verify(writer, never()).importAll(any());
  }

  @Test
  void aDryRunListsReinvestedDividends() throws Exception {
    royalLondonGives(List.of(), reinvested());

    assertThat(planOf(ROYAL_LONDON)).contains("| pension | Dividend exgr |");
    verify(writer, never()).importAll(any());
  }

  @Test
  void anUnknownFundDoesNotKeepTheOthersOut(CapturedOutput output) throws Exception {
    royalLondonGives(List.of("the fund [Example New] has no symbol"), reinvested());

    runSites(List.of(ROYAL_LONDON));

    assertThat(created()).extracting(NewTransaction::title).containsExactly("Dividend exgr");
    assertThat(output).contains("Problem: ").contains("the fund [Example New] has no symbol");
  }

  /** Unlike a Great Eastern credit, which waits for its dividend. */
  @Test
  void aCreditWithARoyalLondonNumberGoesThroughTheRules() throws Exception {
    gives(ocbcService, debit("360 Account", transaction("50.25", "ROYAL LONDON 9876543210")));
    royalLondonGives(List.of());

    runSites(List.of(OCBC, ROYAL_LONDON));

    verify(categorizer).suggest("ROYAL LONDON 9876543210");
    assertThat(created()).hasSize(1);
  }

  @Test
  void aRoyalLondonPolicyIsNoAccountToPairTransfersWith() throws Exception {
    List<Site> sites = ConfigReader.read("{" + OCBC + "," + ROYAL_LONDON + "}");

    assertThat(BanktivitySyncApplication.banktivityAccounts(sites)).containsExactly("ocbc savings");
  }

  private static FundPrice examplePrice() {
    return new FundPrice("exgr", "Example Growth", new BigDecimal("1.5"), LocalDate.of(2027, 1, 1));
  }

  @Test
  void spellingsOfAnOcbcNameAreTheSameOnTheWebsite() {
    assertThat(List.of("360 Account", "360-account", "360ACCOUNT"))
        .extracting(AccountUtils::getCleanedAccount)
        .containsOnly("360account");
  }
}
