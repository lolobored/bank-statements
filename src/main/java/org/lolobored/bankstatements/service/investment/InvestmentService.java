package org.lolobored.bankstatements.service.investment;

import org.lolobored.bankstatements.model.config.Account;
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
  InvestmentDownload download(WebDriver driver, WebDriverWait wait, Account account)
      throws Exception;
}
