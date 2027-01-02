package org.lolobored.banktivitysync.service.investment;

import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;

/**
 * Reads the investment accounts of one bank, in the session its scraper has logged in to. Each bank
 * that has some gets its own implementation.
 */
public interface InvestmentService {

  /**
   * @param account an {@link Account#INVESTMENT} account
   */
  InvestmentReading read(WebDriver driver, WebDriverWait wait, Account account, Wanted wanted)
      throws Exception;
}
