package org.lolobored.bankstatements.service.investment;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What was read from OCBC's Wealth Portfolio.
 *
 * @param rows the transactions, already mapped
 * @param cash the account's cash on the Holdings tab
 * @param unitsByFund the units on the Holdings tab, by OCBC's fund name
 */
public record WealthDownload(
    WealthMapper.Result rows, BigDecimal cash, Map<String, BigDecimal> unitsByFund) {}
