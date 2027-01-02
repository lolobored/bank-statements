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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.bitwarden.BitwardenService;
import org.lolobored.banktivitysync.service.browser.BrowserFactory.Browser;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.filter.StatementsFilterService;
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
  void everySiteButThePriceSitesHasAService() {
    assertThat(servicesOfMocks().keySet())
        .containsExactlyInAnyOrderElementsOf(
            EnumSet.complementOf(
                EnumSet.of(KnownSite.GREAT_EASTERN, KnownSite.ROYAL_LONDON, KnownSite.YAHOO)));
  }

  @Test
  void sitesNotAvailableYetAreNotOpened() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"great eastern": {"accounts": [{"id": "1", "funds": {"F": "f"}}]},
             "uob": {"accounts": [{"id": "2", "banktivityAccount": "a"}]},
             "royal london": {"accounts": [{"id": "3", "funds": {"F": "f"}}]},
             "yahoo": {"funds": {"D05.SI": "d05.si"}},
             "ocbc": {"accounts": [{"id": "4", "funds": {"F": "f"}}]}}
            """);

    assertThat(BanktivitySyncApplication.sitesToOpen(sites, servicesOfMocks()))
        .extracting(Site::getName)
        .containsExactly("uob", "ocbc");
  }

  @Test
  void aSiteWithNothingWantedFromItIsNotOpened() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"uob": {"accounts": [{"id": "1"}]},
             "amex": {"accounts": [{"id": "2", "banktivityAccount": "card"}]}}
            """);

    assertThat(BanktivitySyncApplication.sitesToOpen(sites, servicesOfMocks()))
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

    runWithUobOnly();

    verifyNoInteractions(filter);
    assertThat(directory.resolve("plan.md")).doesNotExist();
  }

  @Test
  void anInterruptedSiteLeavesNoScreenshot() throws Exception {
    when(openBrowsers.isClosing()).thenReturn(true);
    when(uobService.download(any(), any(), any(), any()))
        .thenThrow(new IllegalStateException("closed"));

    runWithUobOnly();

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

  private Map<KnownSite, SiteService> servicesOfMocks() {
    for (Field field : BanktivitySyncApplication.class.getDeclaredFields()) {
      if (SiteService.class.isAssignableFrom(field.getType())) {
        ReflectionTestUtils.setField(application, field.getName(), mock(field.getType()));
      }
    }
    return application.siteServices();
  }

  /** A dry run of one bank, with no browser: the one "opened" is a mock. */
  private void runWithUobOnly() throws Exception {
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
            "banktivityService", mock(BanktivityService.class),
            "configValidationService", mock(ConfigValidationService.class),
            "bitwardenService", mock(BitwardenService.class),
            "transactionDeduplicationService", mock(TransactionDeduplicationService.class));
    collaborators.forEach((name, value) -> ReflectionTestUtils.setField(application, name, value));

    application.run(
        new DefaultApplicationArguments(
            "--json=" + config,
            "--screenshots=" + directory,
            "--import-plan=" + directory.resolve("plan.md")));
  }

  @Test
  void spellingsOfAnOcbcNameAreTheSameOnTheWebsite() {
    assertThat(List.of("360 Account", "360-account", "360ACCOUNT"))
        .extracting(AccountUtils::getCleanedAccount)
        .containsOnly("360account");
  }
}
