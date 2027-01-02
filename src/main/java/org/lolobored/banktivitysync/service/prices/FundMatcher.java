package org.lolobored.banktivitysync.service.prices;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Finds the configured funds among those a page shows. */
public final class FundMatcher {

  /** Non-breaking spaces included. */
  private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

  public record Result(List<FundPrice> prices, List<String> problems) {}

  private FundMatcher() {}

  /**
   * A configured name is the site's full name, compared without regard to case and spacing. A fund
   * that isn't found, that has no price or whose name is configured for another symbol too is a
   * problem, never a guess.
   *
   * @param funds Banktivity's symbol by the configured fund name
   */
  public static Result match(Map<String, String> funds, List<FundRow> rows, LocalDate date) {
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    // the configured names by what they are compared as
    Map<String, List<String>> names =
        funds.keySet().stream()
            .collect(
                Collectors.groupingBy(
                    FundMatcher::normalized, LinkedHashMap::new, Collectors.toList()));
    names.forEach((wanted, spellings) -> {
      // Banktivity finds a symbol whatever its case
      if (spellings.stream().map(f -> funds.get(f).toLowerCase(Locale.ROOT)).distinct().count()
          > 1) {
        problems.add(
            "funds "
                + bracketed(spellings.stream().sorted())
                + " are one name with different symbols: no price for any");
        return;
      }
      List<FundRow> found =
          rows.stream().filter(row -> normalized(row.name()).equals(wanted)).toList();
      // 1.5 and 1.50 are the same price
      TreeSet<BigDecimal> values =
          found.stream()
              .map(FundRow::price)
              .filter(price -> price != null && price.signum() > 0)
              .collect(Collectors.toCollection(TreeSet::new));
      for (String fund : spellings) {
        if (found.isEmpty()) {
          problems.add(
              "fund [" + fund + "] is not on the page, which shows " + shown(rows, wanted));
        } else if (values.size() != 1) {
          problems.add(
              "fund ["
                  + fund
                  + "] has "
                  + (values.isEmpty() ? "no price" : "several prices: " + values)
                  + " on the page");
        } else {
          prices.add(new FundPrice(funds.get(fund), fund, values.first(), date));
        }
      }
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

  /** What a name is compared as. */
  public static String normalized(String name) {
    return SPACES.matcher(name).replaceAll(" ").strip().toLowerCase(Locale.ROOT);
  }

  /** The page's names, those containing the wanted one first: its full name may be among them. */
  private static String shown(List<FundRow> rows, String wanted) {
    return bracketed(
        rows.stream()
            .map(FundRow::name)
            .distinct()
            .sorted(Comparator.comparing(name -> !normalized(name).contains(wanted))));
  }

  private static String bracketed(Stream<String> names) {
    return names.map(name -> "[" + name + "]").collect(Collectors.joining(", "));
  }
}
