package org.lolobored.banktivitysync.service.investment.policy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dedup.TransactionDeduplicationService;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Makes reinvested dividends of the "Transactions" tab of a Royal London policy. */
public final class RoyalLondonTransactionTable {

  private static final Logger logger = LoggerFactory.getLogger(RoyalLondonTransactionTable.class);

  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(ResolverStyle.STRICT);

  /** Units the insurer adds every month, and its yearly ProfitShare. */
  private static final Set<String> DIVIDENDS =
      Set.of("regular amc", "transfer amc", "regular psa", "transfer psa");

  private static final Set<String> SWITCHES = Set.of("regular switch", "transfer switch");

  private static final BigDecimal CENT = new BigDecimal("0.01");
  private static final BigDecimal HALF_UNIT_STEP = new BigDecimal("0.0005");

  /** In pounds: prices have 2 decimals in pence. */
  private static final BigDecimal HALF_PRICE_STEP = new BigDecimal("0.00005");

  private record Figures(BigDecimal units, BigDecimal price, BigDecimal amount) {}

  private RoyalLondonTransactionTable() {}

  /** Switches between funds are left to the user. */
  public static PolicyTransactions read(
      Account policy, List<RoyalLondonTransactionRow> rows, LocalDate today) {
    List<PolicyTrade> trades = new ArrayList<>();
    List<String> toCheck = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    Set<String> unknownFunds = new HashSet<>();
    for (RoyalLondonTransactionRow row : rows) {
      LocalDate date = date(row.date());
      if (date != null && date.isBefore(today.minusDays(FundTransactionTable.MAX_AGE_DAYS))) {
        continue;
      }
      String type = PolicyRows.withSingleSpaces(row.type());
      if (date == null || type.isEmpty() || row.fund().isBlank()) {
        problems.add(problem(policy, row, "can't be understood"));
        continue;
      }
      // before the type: a switch is the first to show a new fund
      List<String> symbols = PolicyRows.symbols(policy.getTransactionFunds(), row.fund());
      if (symbols.size() != 1) {
        if (unknownFunds.add(FundMatcher.normalized(row.fund()))) {
          problems.add(
              policy.describeInvestment()
                  + ": the transactions of the fund ["
                  + PolicyRows.shown(row.fund(), policy)
                  + "] are not imported, as it has "
                  + (symbols.isEmpty() ? "no symbol" : "several symbols")
                  + " in \"transactionFunds\". Has the policy's fund changed?");
        }
        continue;
      }
      String known = type.toLowerCase(Locale.ROOT);
      if (SWITCHES.contains(known)) {
        logger.info("  Left out, to enter by hand: {} on {}", type, date);
        continue;
      }
      if (!DIVIDENDS.contains(known)) {
        toCheck.add(
            PolicyRows.shown(type, policy)
                + " of ["
                + PolicyRows.shown(row.fund(), policy)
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
      trades.add(
          new PolicyTrade(
              policy.getBanktivityAccount(),
              Kind.REINVESTED_DIVIDEND,
              type,
              symbols.get(0),
              date,
              figures.units(),
              figures.price(),
              figures.amount(),
              TransactionDeduplicationService.dateTolerance(policy)));
    }
    return new PolicyTransactions(trades, toCheck, problems);
  }

  private static LocalDate date(String text) {
    try {
      return LocalDate.parse(PolicyRows.withoutSpaces(text), DATE);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** Null unless they are all there, positive, and agree. */
  private static Figures figures(RoyalLondonTransactionRow row) {
    BigDecimal amount = PolicyRows.number(row.amount());
    BigDecimal pence = PolicyRows.number(row.price());
    BigDecimal units = PolicyRows.number(row.units());
    if (amount == null || pence == null || units == null) return null;
    if (amount.signum() == 0 || pence.signum() == 0 || units.signum() == 0) return null;
    BigDecimal price = pence.movePointLeft(2);
    BigDecimal rounding =
        CENT.add(HALF_UNIT_STEP.multiply(price)).add(HALF_PRICE_STEP.multiply(units));
    BigDecimal difference = units.multiply(price).subtract(amount).abs();
    return difference.compareTo(rounding) <= 0 ? new Figures(units, price, amount) : null;
  }

  private static String problem(Account policy, RoyalLondonTransactionRow row, String what) {
    return PolicyRows.problem(
        policy,
        "a row of the transactions " + what,
        row.date(),
        row.fund(),
        row.type(),
        row.amount(),
        row.price(),
        row.units());
  }
}
