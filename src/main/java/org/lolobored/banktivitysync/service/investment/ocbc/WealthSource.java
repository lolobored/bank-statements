package org.lolobored.banktivitysync.service.investment.ocbc;

import java.time.LocalDate;
import java.util.List;

/** The texts of OCBC's Wealth Portfolio, as its page gives them. */
public interface WealthSource {

  /**
   * Returns name, label and figure triples from the Holdings tab.
   *
   * @param prices whether to wait for the last prices too, which may show later
   */
  List<List<String>> readHoldings(boolean prices) throws Exception;

  /**
   * Returns the texts of every row since this date, or since OCBC's oldest one: trade date, title,
   * detail, reference, units, price and amount.
   */
  List<List<String>> readTransactions(LocalDate since) throws Exception;
}
