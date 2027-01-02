package org.lolobored.banktivitysync.service.dividends;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.utils.Failures;

/** Makes dividends of the rows of a policy's page. */
public final class DividendTable {

  /** A bank credits a dividend at most this long after its payment date. */
  public static final int MAX_DAYS = 21;

  /** Non-breaking spaces included. */
  private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

  /** "1,050.25 SGD21 Dec 2026", without its spaces. */
  private static final Pattern PAYMENT =
      Pattern.compile(
          "((?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?)([A-Z]{3})(\\d{1,2}[A-Za-z]{3}\\d{4})");

  private static final DateTimeFormatter DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dMMMuuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  /**
   * @param problems what couldn't be read, without the policy's number
   */
  public record Result(List<PolicyDividend> dividends, List<String> problems) {}

  private record Payment(BigDecimal amount, String currency, LocalDate date) {}

  private DividendTable() {}

  /**
   * Only what is paid into a bank account is a dividend here, and not what is reinvested. A fund
   * that isn't configured is a problem while its credit may still come.
   */
  public static Result read(Account policy, List<DividendRow> rows, LocalDate today) {
    List<PolicyDividend> dividends = new ArrayList<>();
    // the page may hold its table twice
    Set<String> problems = new LinkedHashSet<>();
    for (DividendRow row : rows) {
      String fund = shown(row.fund(), policy);
      if (!isUnderstood(row)) {
        problems.add(
            policy.describeInvestment()
                + ": a row of the dividend table can't be understood: ["
                + fund
                + "] ["
                + shown(row.method(), policy)
                + "] ["
                + shown(row.payment(), policy)
                + "]");
        continue;
      }
      if (!isDirectCredit(row.method())) continue;

      Payment payment = payment(withoutSpaces(row.payment()));
      if (payment == null) {
        problems.add(
            policy.describeInvestment()
                + ": the payment of a dividend of fund ["
                + fund
                + "] can't be read: ["
                + shown(row.payment(), policy)
                + "]");
        continue;
      }
      List<String> symbols = symbols(policy, row.fund());
      if (symbols.size() == 1) {
        PolicyDividend dividend =
            new PolicyDividend(
                policy.getId(),
                policy.getBanktivityAccount(),
                symbols.get(0),
                payment.amount(),
                payment.currency(),
                payment.date());
        if (dividends.stream().noneMatch(other -> isSame(other, dividend))) {
          dividends.add(dividend);
        }
      } else if (!payment.date().isBefore(today.minusDays(MAX_DAYS))) {
        problems.add(
            policy.describeInvestment()
                + ": the dividend of "
                + payment.amount().toPlainString()
                + " "
                + payment.currency()
                + " paid on "
                + payment.date()
                + " is of fund ["
                + fund
                + "], which has "
                + (symbols.isEmpty() ? "no symbol" : "several symbols")
                + " in the config");
      }
    }
    return new Result(dividends, List.copyOf(problems));
  }

  /** Whether the cells can be those of their columns. */
  private static boolean isUnderstood(DividendRow row) {
    return Stream.of(row.fund(), row.method(), row.payment())
            .noneMatch(text -> withoutSpaces(text).isEmpty())
        && !isDirectCredit(row.fund())
        && !isDirectCredit(row.payment());
  }

  private static boolean isDirectCredit(String text) {
    return withoutSpaces(text).toUpperCase(Locale.ROOT).contains("DIRECTCREDIT");
  }

  /** Two dividends of one policy. 50.25 and 50.250 are the same amount. */
  private static boolean isSame(PolicyDividend one, PolicyDividend other) {
    return one.symbol().equalsIgnoreCase(other.symbol())
        && one.amount().compareTo(other.amount()) == 0
        && one.currency().equals(other.currency())
        && one.paid().equals(other.paid());
  }

  /** The different symbols configured for the fund of this full name. */
  private static List<String> symbols(Account policy, String fund) {
    String wanted = FundMatcher.normalized(fund);
    Set<String> known = new HashSet<>();
    return policy.getFunds().entrySet().stream()
        .filter(entry -> FundMatcher.normalized(entry.getKey()).equals(wanted))
        .map(entry -> entry.getValue())
        // Banktivity finds a symbol whatever its case
        .filter(symbol -> known.add(symbol.toLowerCase(Locale.ROOT)))
        .toList();
  }

  /** Null when the text isn't a positive amount, its currency and a date. */
  private static Payment payment(String text) {
    Matcher matcher = PAYMENT.matcher(text);
    if (!matcher.matches()) return null;
    BigDecimal amount = new BigDecimal(matcher.group(1).replace(",", ""));
    if (amount.signum() == 0) return null;
    try {
      return new Payment(amount, matcher.group(2), LocalDate.parse(matcher.group(3), DATE));
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static String withoutSpaces(String text) {
    return SPACES.matcher(text).replaceAll("");
  }

  /** A text of the page, as a problem may show it. */
  private static String shown(String text, Account policy) {
    return Failures.text(SPACES.matcher(text).replaceAll(" ").strip(), List.of(policy.getId()));
  }
}
