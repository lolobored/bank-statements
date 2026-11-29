package org.lolobored.bankstatements;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;

class BankStatementsApplicationTest {

  private static final Path DOWNLOADS = Path.of("/tmp/downloads");

  @Test
  void ocbcIsBotProtected() {
    assertThat(BankStatementsApplication.isBotProtected("ocbc")).isTrue();
  }

  @Test
  void otherBanksAreNotBotProtected() {
    for (String bank :
        List.of("metro", "credit mutuel", "amex", "revolut", "comm bank", "westpac", "uob")) {
      assertThat(BankStatementsApplication.isBotProtected(bank)).as(bank).isFalse();
    }
  }

  @Test
  void botProtectedChromeIsVisibleAndHidesAutomation() {
    Map<String, Object> chrome =
        chromeCaps(BankStatementsApplication.chromeOptions(DOWNLOADS, true));

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void regularChromeIsHeadlessWithoutStealthFlags() {
    Map<String, Object> chrome =
        chromeCaps(BankStatementsApplication.chromeOptions(DOWNLOADS, false));

    assertThat(args(chrome))
        .contains("--headless=new")
        .doesNotContain("--disable-blink-features=AutomationControlled");
    assertThat(chrome).doesNotContainKey("excludeSwitches");
  }

  @Test
  void chromeDownloadsGoToBankDirectory() {
    Map<String, Object> chrome =
        chromeCaps(BankStatementsApplication.chromeOptions(DOWNLOADS, false));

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
}
