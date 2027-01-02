package org.lolobored.banktivitysync.service.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.lolobored.banktivitysync.service.browser.BrowserProfile.BANK;
import static org.lolobored.banktivitysync.service.browser.BrowserProfile.BOT_PROTECTED;
import static org.lolobored.banktivitysync.service.browser.BrowserProfile.FAST_PRICES;
import static org.lolobored.banktivitysync.service.browser.BrowserProfile.PRICES;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.openqa.selenium.PageLoadStrategy;
import org.openqa.selenium.chrome.ChromeOptions;

class BrowserFactoryTest {

  private static final Path DOWNLOADS = Path.of("/tmp/downloads");
  private static final String USER_AGENT =
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko)"
          + " Chrome/158.0.0.0 Safari/537.36";

  @Test
  void eachSiteHasItsKindOfBrowser() {
    for (KnownSite site : KnownSite.values()) {
      BrowserProfile expected =
          switch (site) {
            case OCBC -> BOT_PROTECTED;
            case GREAT_EASTERN, ROYAL_LONDON -> PRICES;
            case YAHOO -> FAST_PRICES;
            default -> BANK;
          };
      assertThat(site.profile()).as(site.key()).isEqualTo(expected);
    }
  }

  @Test
  void botProtectedChromeIsHeadlessWithRegularUserAgentAndHiddenAutomation() {
    Map<String, Object> chrome = chrome(BOT_PROTECTED, false, USER_AGENT);

    assertThat(args(chrome))
        .contains("--headless=new")
        .contains("--user-agent=" + USER_AGENT)
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void botProtectedChromeIsVisibleWhenNoUserAgentIsAvailable() {
    Map<String, Object> chrome = chrome(BOT_PROTECTED, false, null);

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
    assertThat(chrome.get("excludeSwitches")).isEqualTo(List.of("enable-automation"));
  }

  @Test
  void headedBotProtectedChromeIsVisibleWithBrowserUserAgent() {
    Map<String, Object> chrome = chrome(BOT_PROTECTED, true, USER_AGENT);

    assertThat(args(chrome))
        .doesNotContain("--headless=new")
        .noneMatch(a -> a.startsWith("--user-agent="))
        .contains("--disable-blink-features=AutomationControlled");
  }

  @Test
  void bankChromeIsHeadlessWithoutStealthFlags() {
    Map<String, Object> chrome = chrome(BANK, false, USER_AGENT);

    assertThat(args(chrome))
        .containsExactly("--window-size=1920,1080", "--disable-popup-blocking", "--headless=new");
    assertThat(chrome).doesNotContainKey("excludeSwitches");
  }

  @Test
  void headedBankChromeIsVisible() {
    assertThat(args(chrome(BANK, true, null))).doesNotContain("--headless=new");
  }

  @Test
  void bankChromeDownloadsGoToTheSitesDirectory() {
    for (BrowserProfile profile : List.of(BANK, BOT_PROTECTED)) {
      @SuppressWarnings("unchecked")
      Map<String, Object> prefs = (Map<String, Object>) chrome(profile, false, null).get("prefs");
      assertThat(prefs)
          .containsEntry("download.default_directory", DOWNLOADS.toString())
          .containsEntry("profile.default_content_settings.popups", 0);
    }
  }

  @Test
  void priceChromeIsPrivateAndDownloadsNothing() {
    ChromeOptions options = options(PRICES, false, null);
    Map<String, Object> chrome = capability(options);

    assertThat(args(chrome))
        .containsExactlyInAnyOrder(
            "--headless=new",
            "--window-size=1280,900",
            "--disable-popup-blocking",
            "--disable-features=FedCm,FedCmWithoutWellKnownEnforcement",
            "--no-first-run",
            "--no-default-browser-check",
            "--incognito");
    assertThat(chrome).doesNotContainKeys("prefs", "excludeSwitches");
    assertThat(options.asMap()).doesNotContainKey("pageLoadStrategy");
    assertThat(args(chrome(PRICES, true, null))).doesNotContain("--headless=new");
  }

  @Test
  void fastPriceChromeDoesNotWaitForThePageAndIsAlwaysHeadless() {
    for (boolean headed : new boolean[] {false, true}) {
      ChromeOptions options = options(FAST_PRICES, headed, null);
      Map<String, Object> chrome = capability(options);

      assertThat(args(chrome))
          .containsExactlyInAnyOrder(
              "--headless=new",
              "--window-size=1280,900",
              "--no-first-run",
              "--disable-popup-blocking",
              "--disable-features=FedCm,FedCmWithoutWellKnownEnforcement",
              "--incognito");
      assertThat(chrome).doesNotContainKeys("prefs", "excludeSwitches");
      assertThat(options.asMap()).containsEntry("pageLoadStrategy", PageLoadStrategy.NONE);
    }
  }

  private static ChromeOptions options(BrowserProfile profile, boolean headed, String userAgent) {
    return BrowserFactory.chromeOptions(profile, DOWNLOADS, headed, userAgent);
  }

  private static Map<String, Object> chrome(
      BrowserProfile profile, boolean headed, String userAgent) {
    return capability(options(profile, headed, userAgent));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> capability(ChromeOptions options) {
    return (Map<String, Object>) options.asMap().get(ChromeOptions.CAPABILITY);
  }

  @SuppressWarnings("unchecked")
  private static List<String> args(Map<String, Object> chrome) {
    return (List<String>) chrome.get("args");
  }

  @Test
  void aPageHasOneMinuteToLoad() {
    for (BrowserProfile profile : BrowserProfile.values()) {
      ChromeOptions options = BrowserFactory.chromeOptions(profile, DOWNLOADS, false, null);
      assertThat(options.getCapability("timeouts"))
          .as(profile.name())
          .isEqualTo(Map.of("pageLoad", 60_000L));
    }
  }
}
