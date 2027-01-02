package org.lolobored.banktivitysync.service.sites.prices;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.utils.Failures;
import org.lolobored.banktivitysync.utils.Screenshots;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;

/** The prices of the funds of each policy, a policy being an account whose id is its number. */
final class PolicyPrices {

  private static final Logger logger = LoggerFactory.getLogger(PolicyPrices.class);

  /** Reads the funds of one policy from the site. */
  @FunctionalInterface
  interface PolicyFunds {
    List<FundRow> read(String policyNumber) throws InterruptedException;
  }

  private PolicyPrices() {}

  /** Reads the policies in this browser, until it is closed or the thread is interrupted. */
  static SiteResult read(
      Site site,
      PolicyFunds policies,
      WebDriver driver,
      OpenBrowsers openBrowsers,
      ApplicationArguments arguments)
      throws Exception {
    return read(
        site,
        policies,
        // Ctrl-C closes the browsers without interrupting this thread
        () -> openBrowsers.isClosing() || Thread.currentThread().isInterrupted(),
        () -> Screenshots.save(driver, site.getName(), Screenshots.directory(arguments)));
  }

  /**
   * Goes on after a policy that fails.
   *
   * @param stopped whether the run is being stopped: a failure is then no problem of the policy
   * @param keepPage takes a picture of the page a policy failed on, before the next one is opened
   * @throws Exception when stopped, or when no policy could be read
   */
  static SiteResult read(
      Site site, PolicyFunds policies, BooleanSupplier stopped, Runnable keepPage)
      throws Exception {
    List<String> ids =
        site.getAccounts().stream().map(Account::getId).filter(Objects::nonNull).toList();
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    Exception failure = null;
    boolean somethingRead = false;
    for (Account account : site.getAccounts()) {
      if (account.getFunds().isEmpty()) continue;
      logger.info("Reading {}", account.describeInvestment());
      try {
        FundMatcher.Result result =
            FundMatcher.match(account.getFunds(), policies.read(account.getId()), LocalDate.now());
        result.prices().forEach(p -> logger.info("  {} {}", p.fund(), p.price().toPlainString()));
        prices.addAll(result.prices());
        problems.addAll(result.problems());
        somethingRead = true;
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        if (stopped.getAsBoolean()) throw e;
        keepPage.run();
        Exception copy = Failures.copy(e, ids);
        logger.error("Could not read {}", account.describeInvestment(), copy);
        problems.add(account.describeInvestment() + " could not be read: " + Failures.text(e, ids));
        if (failure == null) failure = copy;
      }
    }
    if (!somethingRead && failure != null) {
      throw new IOException(String.join("; ", problems), failure);
    }
    return new SiteResult(List.of(), prices, problems);
  }
}
