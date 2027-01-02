package org.lolobored.banktivitysync;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.text.similarity.LevenshteinDistance;
import org.lolobored.banktivitysync.service.browser.BrowserFactory.Browser;

/**
 * The options of the command line. Any other argument is refused, as a mistyped --dry-run would
 * otherwise start a real import.
 */
final class Options {

  /** In a {@link #KNOWN} option, that it takes no value. */
  private static final String NO_VALUE = "";

  /** The script's option, which has a message of its own when it gets here. */
  private static final String DRY_RUN = "dry-run";

  /** Every option, with how its value is written. */
  static final Map<String, String> KNOWN =
      new TreeMap<>(
          Map.ofEntries(
              Map.entry("banktivity-cli", "<path>"),
              Map.entry("banktivity-vault", "<path>"),
              Map.entry("browser", "<name>"),
              Map.entry("date", "<yyyy-MM-dd>"),
              Map.entry("days", "<n>"),
              Map.entry("dedup-report", "<file>"),
              Map.entry(DRY_RUN, NO_VALUE),
              Map.entry("headed", NO_VALUE),
              Map.entry("import-backups", "<dir>"),
              Map.entry("import-plan", "<file>"),
              Map.entry("json", "<path>"),
              Map.entry("month", NO_VALUE),
              Map.entry("monthly", NO_VALUE),
              Map.entry("only", "prices or --only=transactions"),
              Map.entry("otp-file", NO_VALUE),
              Map.entry("otp-messages", NO_VALUE),
              Map.entry("rules-report", "<file>"),
              Map.entry("rules-since", "<yyyy-MM-dd>"),
              Map.entry("screenshots", "<dir>"),
              Map.entry("sequential", NO_VALUE),
              Map.entry("undo-import", NO_VALUE)));

  private static final Pattern DASHES_AND_NAME = Pattern.compile("(-+)([A-Za-z0-9-]*)");

  /** What is wrong with the value of each option that doesn't take just any. */
  private static final Map<String, Check> CHECKS =
      Map.of(
          "browser",
          new Check(v -> Browser.named(v).isPresent(), "has to be chrome, firefox or safari"),
          "days",
          new Check(
              v -> Integer.parseInt(v) >= 0, "has to be a whole number of days, such as --days=30"),
          "date",
          new Check(v -> LocalDate.parse(v) != null, "has to be a real date: --date=<yyyy-MM-dd>"));

  private record Check(Predicate<String> accepts, String otherwise) {
    boolean refuses(String value) {
      try {
        return !accepts.test(value);
      } catch (NumberFormatException | DateTimeParseException e) {
        return true;
      }
    }
  }

  /** How many letters a mistyped option may differ by to be recognised. */
  private static final int MAX_TYPOS = 2;

  private Options() {}

  /**
   * What is wrong with the first argument that can't be accepted, if there is one. Only names of
   * options are shown: anything else may be a secret.
   */
  static Optional<String> problem(List<String> args) {
    String previous = null;
    Set<String> given = new HashSet<>();
    for (int i = 0; i < args.size(); i++) {
      String arg = args.get(i);
      Matcher matcher = DASHES_AND_NAME.matcher(arg);
      if (!matcher.lookingAt()) {
        String after = previous == null ? "" : ", after --" + previous + ",";
        return refusal("argument " + (i + 1) + after + " is not an option.");
      }
      String name = matcher.group(2);
      String value = KNOWN.get(name);
      if (!matcher.group(1).equals("--") || value == null) {
        return refusal("unknown option " + matcher.group() + "." + suggestion(name));
      }
      if (name.equals(DRY_RUN)) {
        return Optional.of(
            "--dry-run is an option of the banktivity-sync script, which takes it without a value."
                + " The jar takes --import-plan=<file> instead");
      }
      String rest = arg.substring(matcher.end());
      if (value.equals(NO_VALUE)) {
        if (!rest.isEmpty()) return Optional.of("--" + name + " takes no value");
      } else if (!rest.startsWith("=") || rest.substring(1).isBlank()) {
        return Optional.of("--" + name + " needs a value: " + written(name) + ", without a space");
      }
      if (!given.add(name)) {
        return Optional.of(
            "--" + name + " is given more than once, and only one of them could be used");
      }
      Check check = CHECKS.get(name);
      if (check != null && check.refuses(rest.substring(1))) {
        return Optional.of("--" + name + " " + check.otherwise());
      }
      previous = name;
    }
    return Optional.empty();
  }

  private static Optional<String> refusal(String problem) {
    return Optional.of(
        problem
            + " The options are: "
            + KNOWN.keySet().stream()
                .map(name ->
                    written(name)
                        + (name.equals(DRY_RUN) ? " (with the banktivity-sync script)" : ""))
                .collect(Collectors.joining(", ")));
  }

  private static String written(String name) {
    String value = KNOWN.get(name);
    return "--" + name + (value.equals(NO_VALUE) ? "" : "=" + value);
  }

  private static String suggestion(String name) {
    LevenshteinDistance distance = LevenshteinDistance.getDefaultInstance();
    return KNOWN.keySet().stream()
        .min(Comparator.comparing(known -> distance.apply(known, name)))
        .filter(known -> distance.apply(known, name) <= MAX_TYPOS)
        .map(known -> " Did you mean --" + known + "?")
        .orElse("");
  }
}
