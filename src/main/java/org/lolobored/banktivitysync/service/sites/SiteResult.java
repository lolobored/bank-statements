package org.lolobored.banktivitysync.service.sites;

import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.prices.FundPrice;

/**
 * What was read from a site.
 *
 * @param problems what couldn't be read, when something else could
 */
public record SiteResult(
    List<Statement> statements,
    List<FundPrice> prices,
    List<PolicyDividend> dividends,
    List<String> problems) {

  /** For a site without dividends of policies. */
  public SiteResult(List<Statement> statements, List<FundPrice> prices, List<String> problems) {
    this(statements, prices, List.of(), problems);
  }
}
