package org.lolobored.banktivitysync.service.investment.policy;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.utils.Failures;

/** What the tables of a policy's page have in common. */
public final class PolicyRows {

  /** A positive number, with or without thousands separators. */
  public static final String NUMBER = "((?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?)";

  /** Non-breaking spaces included. */
  private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

  private static final DateTimeFormatter DATE =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .appendPattern("dMMMuuuu")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private PolicyRows() {}

  public static String withoutSpaces(String text) {
    return SPACES.matcher(text).replaceAll("");
  }

  public static String withSingleSpaces(String text) {
    return SPACES.matcher(text).replaceAll(" ").strip();
  }

  /** "21 Dec 2026", whatever its spaces. Null when it isn't a date. */
  public static LocalDate date(String text) {
    try {
      return LocalDate.parse(withoutSpaces(text), DATE);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** The different symbols configured for the fund of this full name. */
  public static List<String> symbols(Account policy, String fund) {
    String wanted = FundMatcher.normalized(fund);
    Set<String> known = new HashSet<>();
    return policy.getFunds().entrySet().stream()
        .filter(entry -> FundMatcher.normalized(entry.getKey()).equals(wanted))
        .map(Map.Entry::getValue)
        // Banktivity finds a symbol whatever its case
        .filter(symbol -> known.add(symbol.toLowerCase(Locale.ROOT)))
        .toList();
  }

  /** A text of the page, as a problem may show it. */
  public static String shown(String text, Account policy) {
    return Failures.text(withSingleSpaces(text), List.of(policy.getId()));
  }
}
