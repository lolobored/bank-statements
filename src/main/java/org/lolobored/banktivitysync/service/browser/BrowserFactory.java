package org.lolobored.banktivitysync.service.browser;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.openqa.selenium.PageLoadStrategy;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.firefox.FirefoxDriver;
import org.openqa.selenium.firefox.FirefoxOptions;
import org.openqa.selenium.firefox.FirefoxProfile;
import org.openqa.selenium.safari.SafariDriver;
import org.openqa.selenium.safari.SafariOptions;

/**
 * Starts the browser of a site. Driver binaries are resolved by Selenium Manager on each start,
 * matching the installed browser version (WebDriverManager cached a stale Chrome version after
 * updates).
 */
public class BrowserFactory {

  public enum Browser {
    CHROME,
    FIREFOX,
    SAFARI;

    /** The browser an option names, in any case. */
    public static Optional<Browser> named(String name) {
      return Arrays.stream(values())
          .filter(b -> b.name().equalsIgnoreCase(name.trim()))
          .findFirst();
    }
  }

  /**
   * After that, the site fails and the run goes on. Selenium's own limit is 5 minutes, which one
   * site that doesn't answer would make the whole run wait.
   */
  private static final Duration PAGE_LOAD_LIMIT = Duration.ofMinutes(1);

  private final Browser browser;
  private final boolean headed;
  private final String regularUserAgent;

  /**
   * @param regularUserAgent what replaces headless Chrome's user-agent for {@link
   *     BrowserProfile#BOT_PROTECTED}, or null when it isn't known
   */
  public BrowserFactory(Browser browser, boolean headed, String regularUserAgent) {
    this.browser = browser;
    this.headed = headed;
    this.regularUserAgent = regularUserAgent;
  }

  /**
   * @param downloads where a bank's downloads go
   */
  public WebDriver create(BrowserProfile profile, Path downloads) {
    // FAST_PRICES relies on Chrome, whichever browser was asked for
    Browser used = profile == BrowserProfile.FAST_PRICES ? Browser.CHROME : browser;
    return switch (used) {
      case CHROME -> new ChromeDriver(chromeOptions(profile, downloads, headed, regularUserAgent));
      case FIREFOX -> new FirefoxDriver(firefoxOptions(profile, downloads));
      case SAFARI -> {
        SafariOptions options = new SafariOptions();
        options.setPageLoadTimeout(PAGE_LOAD_LIMIT);
        yield new SafariDriver(options);
      }
    };
  }

  static ChromeOptions chromeOptions(
      BrowserProfile profile, Path downloads, boolean headed, String regularUserAgent) {
    ChromeOptions options =
        switch (profile) {
          case BANK, BOT_PROTECTED -> bankChrome(profile, downloads, headed, regularUserAgent);
          case PRICES -> pricesChrome(headed);
          case FAST_PRICES -> fastPricesChrome();
        };
    options.setPageLoadTimeout(PAGE_LOAD_LIMIT);
    return options;
  }

  private static ChromeOptions bankChrome(
      BrowserProfile profile, Path downloads, boolean headed, String regularUserAgent) {
    boolean botProtected = profile == BrowserProfile.BOT_PROTECTED;
    // bot-protected banks only run headless when a regular user-agent can replace the headless one
    boolean headless = !headed && (!botProtected || regularUserAgent != null);
    ChromeOptions options = new ChromeOptions();
    options.addArguments("--window-size=1920,1080", "--disable-popup-blocking");
    if (headless) {
      options.addArguments("--headless=new");
    }
    if (botProtected) {
      // No navigator.webdriver flag / "controlled by automated software" switch
      options.addArguments("--disable-blink-features=AutomationControlled");
      options.setExperimentalOption("excludeSwitches", List.of("enable-automation"));
      if (headless) {
        options.addArguments("--user-agent=" + regularUserAgent);
      }
    }
    Map<String, Object> prefs = new HashMap<>();
    prefs.put("profile.default_content_settings.popups", 0);
    prefs.put("download.default_directory", downloads.toAbsolutePath().toString());
    options.setExperimentalOption("prefs", prefs);
    return options;
  }

  private static ChromeOptions pricesChrome(boolean headed) {
    ChromeOptions options = new ChromeOptions();
    if (!headed) {
      options.addArguments("--headless=new");
    }
    options.addArguments(
        "--window-size=1280,900",
        "--disable-popup-blocking",
        "--disable-features=FedCm,FedCmWithoutWellKnownEnforcement",
        "--no-first-run",
        "--no-default-browser-check",
        "--incognito");
    return options;
  }

  private static ChromeOptions fastPricesChrome() {
    ChromeOptions options = new ChromeOptions();
    options.addArguments(
        "--headless=new",
        "--window-size=1280,900",
        "--no-first-run",
        "--disable-popup-blocking",
        "--disable-features=FedCm,FedCmWithoutWellKnownEnforcement",
        "--incognito");
    options.setPageLoadStrategy(PageLoadStrategy.NONE);
    return options;
  }

  private FirefoxOptions firefoxOptions(BrowserProfile profile, Path downloads) {
    FirefoxOptions options = new FirefoxOptions();
    options.setPageLoadTimeout(PAGE_LOAD_LIMIT);
    if (!headed && profile != BrowserProfile.BOT_PROTECTED) {
      options.addArguments("--headless");
    }
    if (profile == BrowserProfile.BANK || profile == BrowserProfile.BOT_PROTECTED) {
      FirefoxProfile firefoxProfile = new FirefoxProfile();
      firefoxProfile.setPreference("browser.download.folderList", 2);
      firefoxProfile.setPreference("browser.download.manager.showWhenStarting", false);
      firefoxProfile.setPreference("browser.download.dir", downloads.toAbsolutePath().toString());
      firefoxProfile.setPreference("browser.helperApps.neverAsk.saveToDisk", "application/x-gzip");
      options.setProfile(firefoxProfile);
    }
    return options;
  }
}
