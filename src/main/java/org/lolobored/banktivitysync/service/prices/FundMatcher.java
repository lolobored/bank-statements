package org.lolobored.banktivitysync.service.prices;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Finds the configured funds among those a page shows. */
public final class FundMatcher {

  /** Non-breaking spaces included. */
  private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

  public record Result(List<FundPrice> prices, List<String> problems) {}

  private FundMatcher() {}

  /**
   * Names are compared without regard to case and spacing. A fund that isn't found, that matches
   * several names or that has no price is a problem, never a guess.
   *
   * @param funds Banktivity's symbol by the configured fund name
   * @param partial whether a configured name may be only a part of the site's
   */
  public static Result match(
      Map<String, String> funds, List<FundRow> rows, boolean partial, LocalDate date) {
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    funds.forEach((fund, symbol) -> {
      String wanted = normalized(fund);
      List<FundRow> found =
          rows.stream().filter(row -> normalized(row.name()).equals(wanted)).toList();
      if (found.isEmpty() && partial) {
        found = rows.stream().filter(row -> normalized(row.name()).contains(wanted)).toList();
      }
      if (found.isEmpty()) {
        problems.add("fund [" + fund + "] is not on the page, which shows " + names(rows));
        return;
      }
      if (found.stream().map(row -> normalized(row.name())).distinct().count() > 1) {
        problems.add("fund [" + fund + "] matches several funds: " + names(found));
        return;
      }
      // 1.5 and 1.50 are the same price
      TreeSet<BigDecimal> values =
          found.stream()
              .map(FundRow::price)
              .filter(price -> price != null && price.signum() > 0)
              .collect(Collectors.toCollection(TreeSet::new));
      if (values.size() != 1) {
        problems.add(
            "fund ["
                + fund
                + "] has "
                + (values.isEmpty() ? "no price" : "several prices: " + values)
                + " on the page");
        return;
      }
      prices.add(new FundPrice(symbol, fund, values.first(), date));
    });
    return new Result(prices, problems);
  }

  /** "1,234.50" as a number; null for anything that isn't one. */
  public static BigDecimal price(String text) {
    if (text == null) {
      return null;
    }
    try {
      return new BigDecimal(text.replace(",", "").trim());
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static String normalized(String name) {
    return SPACES.matcher(name).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
  }

  private static String names(List<FundRow> rows) {
    return rows.stream().map(row -> "[" + row.name() + "]").collect(Collectors.joining(", "));
  }
}
