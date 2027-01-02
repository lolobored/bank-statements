package org.lolobored.bankstatements.service.investment;

import java.util.Locale;
import java.util.Map;

/** Finds Banktivity's symbol for a bank's fund name, whatever its case and spaces. */
public final class FundSymbols {

  private FundSymbols() {}

  /** Returns the symbol, or null when the fund isn't in the config. */
  public static String find(Map<String, String> funds, String fund) {
    String wanted = normalize(fund);
    return funds.entrySet().stream()
        .filter(e -> normalize(e.getKey()).equals(wanted))
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  public static String normalize(String text) {
    return text == null ? "" : text.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
  }
}
