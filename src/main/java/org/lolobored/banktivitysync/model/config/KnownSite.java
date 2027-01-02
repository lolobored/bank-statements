package org.lolobored.banktivitysync.model.config;

import java.util.Arrays;
import java.util.Optional;
import org.lolobored.banktivitysync.service.browser.BrowserProfile;

/** The sites a config can name, with what it doesn't have to say about them. */
public enum KnownSite {
  METRO("metro", "https://personal.metrobankonline.co.uk/MetroBankRetail", 60, true, false),
  AMEX("amex", "https://global.americanexpress.com/login?inav=iNavLnkLog", 60, true, false),
  CREDIT_MUTUEL(
      "credit mutuel", "https://www.creditmutuel.fr/fr/authentification.html", 60, true, false),
  COMM_BANK("comm bank", "https://www.commbank.com.au", 60, true, false),
  WESTPAC("westpac", "https://www.westpac.com.au", 60, true, false),
  UOB(
      "uob",
      "https://pib.uob.com.sg/PIBLogin/Public/processPreCapture.do?keyId=lpc",
      60,
      true,
      false),
  OCBC(
      "ocbc",
      "https://internet.ocbc.com/internet-banking/digital/web/sg/cfo/login/login",
      60,
      true,
      true),
  GREAT_EASTERN(
      "great eastern", "https://uip.greateasternlife.com/econnect-new/#/login", 120, true, true),
  ROYAL_LONDON("royal london", "https://loading.royallondon.com/", 120, true, true),
  REVOLUT("revolut", null, 60, false, false),
  YAHOO("yahoo", null, 60, false, false);

  private final String key;
  private final String url;
  private final int waitTime;
  private final boolean login;
  private final boolean investments;

  KnownSite(String key, String url, int waitTime, boolean login, boolean investments) {
    this.key = key;
    this.url = url;
    this.waitTime = waitTime;
    this.login = login;
    this.investments = investments;
  }

  public static Optional<KnownSite> find(String name) {
    return Arrays.stream(values()).filter(s -> s.key.equals(name)).findFirst();
  }

  /** The site's name in the config file. */
  public String key() {
    return key;
  }

  /** The login page, or null for a site that isn't logged in to. */
  public String url() {
    return url;
  }

  /** In seconds. */
  public int waitTime() {
    return waitTime;
  }

  public boolean hasLogin() {
    return login;
  }

  /** Whether the site can have investment accounts. */
  public boolean hasInvestments() {
    return investments;
  }

  /**
   * Whether the site's investment accounts are policies, which never get the other side of a bank's
   * transfer.
   */
  public boolean hasPolicies() {
    return this == GREAT_EASTERN || this == ROYAL_LONDON;
  }

  /**
   * Whether the site's dividends are paid into a bank account, so that a policy's own transactions
   * are never downloaded.
   */
  public boolean paysDividendsElsewhere() {
    return this == GREAT_EASTERN;
  }

  /** The kind of browser the site needs. */
  public BrowserProfile profile() {
    return switch (this) {
      case OCBC -> BrowserProfile.BOT_PROTECTED;
      case GREAT_EASTERN, ROYAL_LONDON -> BrowserProfile.PRICES;
      case YAHOO -> BrowserProfile.FAST_PRICES;
      case METRO, AMEX, CREDIT_MUTUEL, COMM_BANK, WESTPAC, UOB, REVOLUT -> BrowserProfile.BANK;
    };
  }
}
