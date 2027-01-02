package org.lolobored.banktivitysync.service.sites.prices;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.dividends.DividendRow;
import org.lolobored.banktivitysync.service.dividends.DividendTable;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionRow;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionTable;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTransactions;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.utils.Failures;
import org.lolobored.banktivitysync.utils.Screenshots;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;

/**
 * The fund prices, dividends and fund transactions of each policy, a policy being an account whose
 * id is its number.
 */
final class PolicyPrices {

  private static final Logger logger = LoggerFactory.getLogger(PolicyPrices.class);

  /** Reads the funds of one policy from the site. */
  @FunctionalInterface
  interface PolicyFunds {
    List<FundRow> read(String policyNumber) throws InterruptedException;
  }

  private PolicyPrices() {}

  /**
   * Reads the policies in this browser, until it is closed or the thread is interrupted.
   *
   * @param dividends reads those of the policy that was read last. Null at a site without dividends
   * @param transactions the same for the fund transactions
   */
  static SiteResult read(
      Site site,
      Wanted wanted,
      PolicyFunds policies,
      Supplier<List<DividendRow>> dividends,
      Supplier<List<FundTransactionRow>> transactions,
      WebDriver driver,
      OpenBrowsers openBrowsers,
      ApplicationArguments arguments)
      throws Exception {
    return read(
        site,
        wanted,
        policies,
        dividends,
        transactions,
        // Ctrl-C closes the browsers without interrupting this thread
        () -> openBrowsers.isClosing() || Thread.currentThread().isInterrupted(),
        () -> Screenshots.save(driver, site.getName(), Screenshots.directory(arguments)));
  }

  /**
   * Goes on after a policy that fails. What can't be read of a policy doesn't keep the rest of it
   * from being read.
   *
   * @param dividends reads those of the policy that was read last. Null at a site without dividends
   * @param transactions the same for the fund transactions
   * @param stopped whether the run is being stopped: a failure is then no problem of the policy
   * @param keepPage takes a picture of the page a policy failed on, before the next one is opened
   * @throws Exception when stopped, or when no policy could be read
   */
  static SiteResult read(
      Site site,
      Wanted wanted,
      PolicyFunds policies,
      Supplier<List<DividendRow>> dividends,
      Supplier<List<FundTransactionRow>> transactions,
      BooleanSupplier stopped,
      Runnable keepPage)
      throws Exception {
    List<String> ids =
        site.getAccounts().stream().map(Account::getId).filter(Objects::nonNull).toList();
    List<FundPrice> prices = new ArrayList<>();
    List<PolicyDividend> paid = new ArrayList<>();
    List<PolicyTrade> trades = new ArrayList<>();
    Map<String, List<String>> toCheck = new LinkedHashMap<>();
    List<String> problems = new ArrayList<>();
    Exception failure = null;
    boolean somethingRead = false;
    for (Account account : site.getAccounts()) {
      boolean imported = wanted.transactions() && account.importsTransactions();
      boolean withDividends = dividends != null && imported;
      boolean withTransactions = transactions != null && imported;
      if (account.getFunds().isEmpty() || !(wanted.prices() || withDividends || withTransactions)) {
        continue;
      }
      String policy = account.describeInvestment();
      logger.info("Reading {}", policy);

      // in this order, by what is being read
      Map<String, Step> steps = new LinkedHashMap<>();
      steps.put(
          policy,
          () -> {
            List<FundRow> funds = policies.read(account.getId());
            if (!wanted.prices()) return false;
            FundMatcher.Result result =
                FundMatcher.match(account.getFunds(), funds, LocalDate.now());
            result
                .prices()
                .forEach(p -> logger.info("  {} {}", p.fund(), p.price().toPlainString()));
            prices.addAll(result.prices());
            problems.addAll(result.problems());
            return true;
          });
      if (withDividends) {
        steps.put(
            "the dividends of " + policy,
            () -> {
              DividendTable.Result result =
                  DividendTable.read(account, dividends.get(), LocalDate.now());
              result.dividends().forEach(dividend -> logger.info("  {}", dividend));
              paid.addAll(result.dividends());
              problems.addAll(result.problems());
              return true;
            });
      }
      if (withTransactions) {
        steps.put(
            "the fund transactions of " + policy,
            () -> {
              PolicyTransactions result =
                  FundTransactionTable.read(account, transactions.get(), LocalDate.now());
              result.trades().forEach(trade -> logger.info("  {}", trade));
              trades.addAll(result.trades());
              if (!result.toCheck().isEmpty()) {
                toCheck
                    .computeIfAbsent(account.getBanktivityAccount(), a -> new ArrayList<>())
                    .addAll(result.toCheck());
              }
              problems.addAll(result.problems());
              return true;
            });
      }
      for (Map.Entry<String, Step> step : steps.entrySet()) {
        String reading = step.getKey();
        try {
          somethingRead |= step.getValue().read();
        } catch (InterruptedException e) {
          throw e;
        } catch (Exception e) {
          if (stopped.getAsBoolean()) throw e;
          keepPage.run();
          Exception copy = Failures.copy(e, ids);
          logger.error("Could not read {}", reading, copy);
          problems.add(reading + " could not be read: " + Failures.text(e, ids));
          if (failure == null) failure = copy;
          // its page isn't open
          if (reading.equals(policy)) break;
        }
      }
    }
    if (!somethingRead && failure != null) {
      throw new IOException(String.join("; ", problems), failure);
    }
    return new SiteResult(List.of(), prices, paid, trades, toCheck, problems);
  }

  /** Reads one part of a policy. */
  @FunctionalInterface
  private interface Step {
    /**
     * @return whether it was something the run wants
     */
    boolean read() throws Exception;
  }
}
