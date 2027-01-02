package org.lolobored.banktivitysync.service.investment;

import java.util.List;
import org.lolobored.banktivitysync.service.prices.FundPrice;

/**
 * What one visit to an investment account gave.
 *
 * @param download null when the transactions weren't wanted or couldn't be read
 * @param problems what couldn't be read, when something else could
 */
public record InvestmentReading(
    List<FundPrice> prices, InvestmentDownload download, List<String> problems) {}
