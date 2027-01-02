package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * What a bank's website says about an investment account.
 *
 * @param entries what Banktivity should get
 * @param toReport the operations to look at by hand, each with the reason
 * @param cash the account's cash now
 * @param unitsByFund the units held now, by the bank's fund name
 */
public record InvestmentDownload(
    List<InvestmentEntry> entries,
    List<String> toReport,
    BigDecimal cash,
    Map<String, BigDecimal> unitsByFund) {}
