package org.lolobored.banktivitysync.service.investment;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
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
   * @param stopped whether the run is being stopped, which is never a problem of the account
   * @param onDashboard whether the browser still shows the page the login led to; set to false once
   *     it has left it
   */
  InvestmentReading read(
      WebDriver driver,
      WebDriverWait wait,
      Account account,
      Wanted wanted,
      BooleanSupplier stopped,
      AtomicBoolean onDashboard)
      throws Exception;
}
