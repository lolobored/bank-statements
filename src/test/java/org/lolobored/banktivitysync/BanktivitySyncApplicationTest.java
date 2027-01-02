package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.openqa.selenium.chrome.ChromeOptions;

class BanktivitySyncApplicationTest {

  private static final Path DOWNLOADS = Path.of("/tmp/downloads");
  private static final String USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
          + " Chrome/158.0.0.0 Safari/537.36";

  @Test
  void ocbcIsBotProtected() {
    assertThat(BanktivitySyncApplication.isBotProtected("ocbc")).isTrue();
  }

  @Test
  void otherBanksAreNotBotProtected() {
    for (String bank :
        List.of("metro", "credit mutuel", "amex", "revolut", "comm bank", "westpac", "uob")) {
      assertThat(BanktivitySyncApplication.isBotProtected(bank)).as(bank).isFalse();
    }
  }

  @Test
  void botProtectedChromeIsHeadlessWithRegularUserAgentAndHiddenAutomation() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, false, true, USER_AGENT));

    assertThat(args(chrome))
        .contains("--headless=new")
        .contains("--user-agent=" + USER_AGENT)
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void botProtectedChromeIsVisibleWhenNoUserAgentIsAvailable() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, false, true, null));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void headedBotProtectedChromeIsVisibleWithBrowserUserAgent() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, true, true, USER_AGENT));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
  }

  @Test
  void regularChromeIsHeadlessWithoutStealthFlags() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, false, false, USER_AGENT));

    assertThat(args(chrome))
        .contains("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .doesNotContain("--disable-blink-features=AutomationControlled");
    assertThat(chrome).doesNotContainKey("excludeSwitches");
  }

  @Test
  void headedRegularChromeIsVisible() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, true, false, null));

    assertThat(args(chrome)).doesNotContain("--headless=new");
  }

  @Test
  void chromeDownloadsGoToBankDirectory() {
    Map<String, Object> chrome =
        chromeCaps(BanktivitySyncApplication.chromeOptions(DOWNLOADS, false, false, null));

    @SuppressWarnings("unchecked")
    Map<String, Object> prefs = (Map<String, Object>) chrome.get("prefs");
    assertThat(prefs).containsEntry("download.default_directory", DOWNLOADS.toString());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> chromeCaps(ChromeOptions opts) {
    return (Map<String, Object>) opts.asMap().get(ChromeOptions.CAPABILITY);
  }

  @SuppressWarnings("unchecked")
  private static List<String> args(Map<String, Object> chrome) {
    return (List<String>) chrome.get("args");
  }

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
  void sitesNotAvailableYetAreNotOpened() throws Exception {
    List<Site> sites =
        ConfigReader.read(
            """
            {"great eastern": {}, "uob": {}, "royal london": {}, "yahoo": {}, "ocbc": {}}
            """);

    assertThat(BanktivitySyncApplication.sitesToOpen(sites))
        .extracting(Site::getName)
        .containsExactly("uob", "ocbc");
  }

  @Test
  void spellingsOfAnOcbcNameAreTheSameOnTheWebsite() {
    assertThat(List.of("360 Account", "360-account", "360ACCOUNT"))
        .extracting(AccountUtils::getCleanedAccount)
        .containsOnly("360account");
  }
}
