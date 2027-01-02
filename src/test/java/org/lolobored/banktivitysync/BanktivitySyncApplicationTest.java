package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Bank;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.openqa.selenium.chrome.ChromeOptions;

class BanktivitySyncApplicationTest {

  private static final Path DOWNLOADS = Path.of("/tmp/downloads");
  private static final String USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
          + " Chrome/158.0.0.0 Safari/537.36";

  @Test
  void configAllowsCommentsAndTrailingCommas() throws Exception {
    String json =
        """
        [
          // OCBC
          {
            "name": "ocbc",
            "accounts": [
              { "accountId": "501-234567-001", "type": "DEBIT" },
              /* not used yet
              { "accountId": "4000-0000-0000-5678", "type": "CREDIT" },
              */
            ],
          },
        ]
        """;

    List<Bank> banks =
        BanktivitySyncApplication.configObjectMapper()
            .readValue(json, new TypeReference<List<Bank>>() {});

    assertThat(banks).singleElement().extracting(Bank::getName).isEqualTo("ocbc");
    assertThat(banks.get(0).getAccounts())
        .extracting(Account::getAccountId)
        .containsExactly("501-234567-001");
  }

  @Test
  void supportedBanksCoverEveryScraper() {
    assertThat(BanktivitySyncApplication.SUPPORTED_BANKS)
        .containsExactlyInAnyOrder(
            "metro", "credit mutuel", "amex", "revolut", "comm bank", "westpac", "uob", "ocbc");
  }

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
    String json =
        """
        [{"name": "ocbc", "accounts": [
            {"accountId": "1", "type": "DEBIT", "banktivityAccount": "savings"},
            {"accountId": "2", "type": "CREDIT", "banktivityAccount": "card"},
            {"accountId": "3", "type": "INVESTMENT", "banktivityAccount": "funds"}]}]
        """;
    List<Bank> banks =
        BanktivitySyncApplication.configObjectMapper()
            .readValue(json, new TypeReference<List<Bank>>() {});

    assertThat(BanktivitySyncApplication.cashAccounts(banks))
        .isEqualTo(java.util.Map.of("funds", "savings"));
  }

  @Test
  void enabledAccountsLeavesOutDisabledBanksAndUnmappedAccounts() throws Exception {
    String json =
        """
        [{"name": "ocbc", "accounts": [{"accountId": "1", "banktivityAccount": "savings"},
                                       {"accountId": "2"}]},
         {"name": "uob", "accounts": [{"accountId": "3", "banktivityAccount": "joint"}]},
         {"name": "amex", "enabled": false,
          "accounts": [{"accountId": "4", "banktivityAccount": "card"}]}]
        """;
    List<Bank> banks =
        BanktivitySyncApplication.configObjectMapper()
            .readValue(json, new TypeReference<List<Bank>>() {});

    assertThat(BanktivitySyncApplication.enabledAccounts(banks))
        .containsExactly("savings", "joint");
  }
}
