package org.lolobored.banktivitysync.model.config;

import java.util.Arrays;
import java.util.Optional;

/** The sites a config can name, with what it doesn't have to say about them. */
public enum KnownSite {
  METRO("metro", "https://personal.metrobankonline.co.uk/MetroBankRetail", 60, true),
  AMEX("amex", "https://global.americanexpress.com/login?inav=iNavLnkLog", 60, true),
  CREDIT_MUTUEL("credit mutuel", "https://www.creditmutuel.fr/fr/authentification.html", 60, true),
  COMM_BANK("comm bank", "https://www.commbank.com.au", 60, true),
  WESTPAC("westpac", "https://www.westpac.com.au", 60, true),
  UOB("uob", "https://pib.uob.com.sg/PIBLogin/Public/processPreCapture.do?keyId=lpc", 60, true),
  OCBC(
      "ocbc",
      "https://internet.ocbc.com/internet-banking/digital/web/sg/cfo/login/login",
      60,
      true),
  GREAT_EASTERN(
      "great eastern", "https://uip.greateasternlife.com/econnect-new/#/login", 120, true),
  ROYAL_LONDON("royal london", "https://loading.royallondon.com/", 45, true),
  REVOLUT("revolut", null, 60, false),
  YAHOO("yahoo", null, 60, false);

  private final String key;
  private final String url;
  private final int waitTime;
  private final boolean login;

  KnownSite(String key, String url, int waitTime, boolean login) {
    this.key = key;
    this.url = url;
    this.waitTime = waitTime;
    this.login = login;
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
}
