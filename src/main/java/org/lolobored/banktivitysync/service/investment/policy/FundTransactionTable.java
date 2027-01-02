package org.lolobored.banktivitysync.service.investment.policy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Makes purchases and fees of the "Fund Transaction Records" of a policy's page. */
public final class FundTransactionTable {

  /** Older rows are left out: that history was entered by hand. */
  public static final int MAX_AGE_DAYS = 60;

  private static final Logger logger = LoggerFactory.getLogger(FundTransactionTable.class);

  /** "10001-Policy Fee--Example Fund": a number that varies, the type and the fund. */
  private static final Pattern TYPE_AND_FUND = Pattern.compile("(?:\\d+ ?- ?)?(.+?) ?-- ?(.+)");

  /** "1.250 SGD40.00", without its spaces. */
  private static final Pattern PRICE_AND_UNITS =
      Pattern.compile(PolicyRows.NUMBER + "([A-Z]{3})" + PolicyRows.NUMBER);

  private static final Pattern AMOUNT = Pattern.compile(PolicyRows.NUMBER + "([A-Z]{3})");

  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final BigDecimal HALF_UNIT_STEP = new BigDecimal("0.005");

  /**
   * @param toCheck rows of an unknown type, one text each
   * @param problems what couldn't be read. Neither shows the policy's number
   */
  public record Result(List<PolicyTrade> trades, List<String> toCheck, List<String> problems) {}

  private record Figures(BigDecimal units, BigDecimal price, BigDecimal amount) {}

  private FundTransactionTable() {}

  /** Welcome bonuses are left to the user. */
  public static Result read(Account policy, List<FundTransactionRow> rows, LocalDate today) {
    List<PolicyTrade> trades = new ArrayList<>();
    List<String> toCheck = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    for (FundTransactionRow row : shownOnce(rows)) {
      LocalDate date = PolicyRows.date(row.date());
      if (date != null && date.isBefore(today.minusDays(MAX_AGE_DAYS))) continue;

      Matcher names = TYPE_AND_FUND.matcher(PolicyRows.withSingleSpaces(row.typeAndFund()));
      if (date == null || !names.matches()) {
        problems.add(problem(policy, row, "can't be understood"));
        continue;
      }
      String type = names.group(1);
      String fund = names.group(2);
      if (type.equalsIgnoreCase("Welcome Bonus")) {
        logger.info("  Left out, to enter by hand: {} on {}", type, date);
        continue;
      }
      Kind kind = kind(type);
      if (kind == null) {
        toCheck.add(
            PolicyRows.shown(type, policy)
                + " of ["
                + PolicyRows.shown(fund, policy)
                + "] on "
                + date
                + ": "
                + PolicyRows.shown(row.amount(), policy));
        continue;
      }
      Figures figures = figures(row);
      if (figures == null) {
        problems.add(problem(policy, row, "has figures that are missing or disagree"));
        continue;
      }
      List<String> symbols = PolicyRows.symbols(policy, fund);
      if (symbols.size() != 1) {
        problems.add(
            problem(
                policy,
                row,
                "is of a fund with "
                    + (symbols.isEmpty() ? "no symbol" : "several symbols")
                    + " in the config"));
        continue;
      }
      trades.add(
          new PolicyTrade(
              policy.getBanktivityAccount(),
              kind,
              type,
              symbols.get(0),
              date,
              figures.units(),
              figures.price(),
              figures.amount(),
              TransactionDeduplicationService.dateTolerance(policy)));
    }
    return new Result(trades, toCheck, problems);
  }

  /**
   * The page may show a table more than once, and a copy may be incomplete or have other spaces.
   * Equal rows of one table are different transactions: each row is kept as often as in the table
   * that has it most.
   */
  private static List<FundTransactionRow> shownOnce(List<FundTransactionRow> rows) {
    List<FundTransactionRow> kept = new ArrayList<>();
    Map<List<String>, Integer> timesKept = new HashMap<>();
    Map<Integer, Map<List<String>, Integer>> timesInTable = new HashMap<>();
    for (FundTransactionRow row : rows) {
      List<String> texts =
          Stream.of(row.typeAndFund(), row.date(), row.priceAndUnits(), row.amount())
              .map(text -> PolicyRows.withoutSpaces(text).toLowerCase(Locale.ROOT))
              .toList();
      int times =
          timesInTable
              .computeIfAbsent(row.table(), t -> new HashMap<>())
              .merge(texts, 1, Integer::sum);
      if (times > timesKept.getOrDefault(texts, 0)) {
        timesKept.put(texts, times);
        kept.add(row);
      }
    }
    return kept;
  }

  private static Kind kind(String type) {
    if (type.equalsIgnoreCase("Net Investment Premium")) return Kind.PURCHASE;
    return type.equalsIgnoreCase("Policy Fee") ? Kind.FEE : null;
  }

  /** Null unless they are all there and agree, which also catches a table read wrongly. */
  private static Figures figures(FundTransactionRow row) {
    Matcher priceAndUnits = PRICE_AND_UNITS.matcher(PolicyRows.withoutSpaces(row.priceAndUnits()));
    Matcher paid = AMOUNT.matcher(PolicyRows.withoutSpaces(row.amount()));
    if (!priceAndUnits.matches() || !paid.matches()) return null;
    if (!priceAndUnits.group(2).equals(paid.group(2))) return null;
    BigDecimal price = number(priceAndUnits.group(1));
    BigDecimal units = number(priceAndUnits.group(3));
    BigDecimal amount = number(paid.group(1));
    if (price.signum() == 0 || units.signum() == 0 || amount.signum() == 0) return null;
    // units are rounded to 2 decimals
    BigDecimal rounding = CENT.add(HALF_UNIT_STEP.multiply(price));
    BigDecimal difference = units.multiply(price).subtract(amount).abs();
    return difference.compareTo(rounding) <= 0 ? new Figures(units, price, amount) : null;
  }

  private static BigDecimal number(String text) {
    return new BigDecimal(text.replace(",", ""));
  }

  private static String problem(Account policy, FundTransactionRow row, String what) {
    return policy.describeInvestment()
        + ": a row of the fund transactions "
        + what
        + ": ["
        + PolicyRows.shown(row.typeAndFund(), policy)
        + "] ["
        + PolicyRows.shown(row.date(), policy)
        + "] ["
        + PolicyRows.shown(row.priceAndUnits(), policy)
        + "] ["
        + PolicyRows.shown(row.amount(), policy)
        + "]";
  }
}
