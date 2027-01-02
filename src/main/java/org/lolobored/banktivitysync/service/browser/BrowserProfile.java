package org.lolobored.banktivitysync.service.browser;

/** The kind of browser a site needs. */
public enum BrowserProfile {
  /** Downloads statements into the site's folder. */
  BANK,
  /**
   * A bank whose bot protection (OCBC: Akamai Bot Manager) answers headless and automated browsers
   * with an "Access Denied" page. With Chrome it runs headless with the automation markers hidden
   * and a regular (non-"HeadlessChrome") user-agent; when the installed Chrome version can't be
   * read to build that user-agent, or with Firefox, it runs in a visible window instead.
   */
  BOT_PROTECTED,
  /** Logs in and reads fund prices off the page. */
  PRICES,
  /** Reads public pages without waiting for them to finish loading. Always headless Chrome. */
  FAST_PRICES
}
