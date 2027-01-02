package org.lolobored.banktivitysync.service.sites.prices;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The prices of the funds of each policy, a policy being an account whose id is its number. */
final class PolicyPrices {

  private static final Logger logger = LoggerFactory.getLogger(PolicyPrices.class);

  /** Reads the funds of one policy from the site. */
  @FunctionalInterface
  interface PolicyFunds {
    List<FundRow> read(String policyNumber) throws InterruptedException;
  }

  private PolicyPrices() {}

  static SiteResult read(Site site, PolicyFunds policies) throws InterruptedException {
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (Account account : site.getAccounts()) {
      if (account.getFunds().isEmpty()) continue;
      logger.info("Fetching {} funds of policy [{}]", account.getFunds().size(), account.getId());
      FundMatcher.Result result =
          FundMatcher.match(
              account.getFunds(), policies.read(account.getId()), true, LocalDate.now());
      result.prices().forEach(p -> logger.info("  {} {}", p.fund(), p.price().toPlainString()));
      prices.addAll(result.prices());
      problems.addAll(result.problems());
    }
    return new SiteResult(List.of(), prices, problems);
  }
}
