package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;

/** Checks an investment account in Banktivity against the bank's website. */
public final class HoldingsComparison {

  /** banktivity-cli gives units as binary numbers, so the last digits can be off. */
  private static final BigDecimal UNITS_TOLERANCE = new BigDecimal("0.00005");

  private HoldingsComparison() {}

  /**
   * @param funds Banktivity's symbol by the bank's fund name
   * @return one line per difference, empty when everything agrees
   */
  public static List<String> differences(
      InvestmentDownload bank, InvestmentPosition banktivity, Map<String, String> funds) {
    List<String> differences = new ArrayList<>();
    if (bank.cash().compareTo(banktivity.cash()) != 0) {
      differences.add(describe("Cash", bank.cash(), banktivity.cash()));
    }
    // the config may write a symbol in another case than Banktivity's
    Map<String, BigDecimal> expected = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    bank.unitsByFund()
        .forEach((fund, units) -> {
          String symbol = FundSymbols.find(funds, fund);
          if (symbol == null) {
            differences.add("Fund not in the config: " + fund + ", " + units.toPlainString());
          } else {
            expected.merge(symbol, units, BigDecimal::add);
          }
        });
    Map<String, BigDecimal> actual = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    actual.putAll(banktivity.unitsBySymbol());
    actual.keySet().forEach(symbol -> expected.putIfAbsent(symbol, BigDecimal.ZERO));
    expected.forEach((symbol, units) -> {
      BigDecimal there = actual.getOrDefault(symbol, BigDecimal.ZERO);
      if (units.subtract(there).abs().compareTo(UNITS_TOLERANCE) > 0) {
        differences.add(describe("Units of " + symbol, units, there));
      }
    });
    return differences;
  }

  private static String describe(String what, BigDecimal bank, BigDecimal banktivity) {
    return what
        + ": bank "
        + bank.toPlainString()
        + ", Banktivity "
        + banktivity.toPlainString()
        + ", difference "
        + bank.subtract(banktivity).toPlainString();
  }
}
