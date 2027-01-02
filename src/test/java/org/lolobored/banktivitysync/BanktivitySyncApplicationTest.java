package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.io.File;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.ImportResult;
import org.lolobored.banktivitysync.model.banktivity.PendingPrice;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.lolobored.banktivitysync.service.bitwarden.BitwardenService;
import org.lolobored.banktivitysync.service.browser.BrowserFactory.Browser;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.directimport.DirectImporter;
import org.lolobored.banktivitysync.service.filter.StatementsFilterService;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.PendingPrices;
import org.lolobored.banktivitysync.service.rules.CategorizationService;
import org.lolobored.banktivitysync.service.rules.Categorizer;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.lolobored.banktivitysync.service.scrapers.UOBService;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.test.util.ReflectionTestUtils;

class BanktivitySyncApplicationTest {

  @TempDir Path directory;

  private final BanktivitySyncApplication application = new BanktivitySyncApplication();
  private final UOBService uobService = mock(UOBService.class);
  private final OpenBrowsers openBrowsers = mock(OpenBrowsers.class);
  private final StatementsFilterService filter = mock(StatementsFilterService.class);
  private final BanktivityService banktivity = mock(BanktivityService.class);
  private final BanktivityWriter writer = mock(BanktivityWriter.class);
  private final WebDriver driver =
      mock(WebDriver.class, withSettings().extraInterfaces(TakesScreenshot.class));

  @Test
  void onlyALineNothingElseMatchedIsAPossibleDuplicate() {
    Transaction weekly = new Transaction();
    Transaction suspect = new Transaction();
    DedupReport report = new DedupReport();
    DedupReport.AccountSection section =
        report.section("1", DedupReport.Mode.BANKTIVITY, "ocbc-savings");
    section.created(weekly, "same amount last week" + DedupReport.MATCHED_ELSEWHERE);
    section.created(suspect, "same amount last week");

    Map<Transaction, String> found = BanktivitySyncApplication.possibleDuplicates(report);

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

    assertThat(BanktivitySyncApplication.sitesToOpen(sites))
        .extracting(Site::getName)
        .containsExactly("amex");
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

    assertThatThrownBy(this::runWithUobOnly).hasMessageContaining("All banks failed");

    assertThat(directory.toFile().list()).anyMatch(name -> name.startsWith("error-uob-"));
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
        .hasMessageContaining("interrupted");

    // the checks before the run read from it: only the writes matter
    verify(writer, never()).importAll(any());
    assertThat(directory.resolve("banktivity-imports")).doesNotExist();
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
      AtomicBoolean interrupted, Runnable whilePreparing, List<FundPrice> prices) throws Exception {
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
          return List.of(statement);
        });
    Categorizer categorizer = mock(Categorizer.class);
    when(categorizer.suggest(any()))
        .thenReturn(new ImportSuggestion("shop", null, null, false, "rule", List.of()));
    CategorizationService categorization = mock(CategorizationService.class);
    when(categorization.load(any(), any())).thenReturn(categorizer);

    Path vault = Files.createDirectories(directory.resolve("Test.bank8"));
    Files.writeString(vault.resolve("core.sql"), "original");
    when(writer.vault()).thenReturn(vault);
    when(writer.canImport()).thenReturn(true);
    when(writer.importAll(any())).thenReturn(List.of(1L));

    ReflectionTestUtils.setField(application, "transactionDeduplicationService", dedup);
    ReflectionTestUtils.setField(application, "categorizationService", categorization);
    ReflectionTestUtils.setField(
        application, "directImporter", new DirectImporter(banktivity, writer, new WriteGuard()));
    runUob();
    return writer;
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

  /** A run of one bank, with no browser: the one "opened" is a mock. */
  private void runUob(String... options) throws Exception {
    Path config =
        Files.writeString(
            directory.resolve("banktivity-sync.json"),
            "{\"uob\": {\"accounts\": [{\"id\": \"1\", \"banktivityAccount\": \"a\"}]}}");
    when(openBrowsers.open(any())).thenReturn(driver);
    Map<String, Object> collaborators =
        Map.of(
            "uobService", uobService,
            "openBrowsers", openBrowsers,
            "statementsFilterService", filter,
            "banktivityService", banktivity,
            "banktivityWriter", writer,
            "configValidationService", mock(ConfigValidationService.class),
            "bitwardenService", mock(BitwardenService.class));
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
        .hasMessageContaining("interrupted");

    assertThat(new PendingPrices(directory.resolve("pending-prices.json")).load())
        .containsExactly(new PendingPrice("exgr", LocalDate.of(2027, 1, 1), new BigDecimal("1.5")));
    assertThat(directory.resolve("banktivity-imports")).doesNotExist();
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
