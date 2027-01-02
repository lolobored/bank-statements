package org.lolobored.banktivitysync;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.apache.commons.text.similarity.LevenshteinDistance;

/**
 * The options of the command line. Any other argument is refused, as a mistyped --dry-run would
 * otherwise start a real import.
 */
final class Options {

  /** Given as --name=value. */
  private static final Set<String> WITH_VALUE =
      Set.of(
          "banktivity-cli",
          "banktivity-vault",
          "browser",
          "date",
          "days",
          "dedup-report",
          "import-backups",
          "import-plan",
          "json",
          "only",
          "rules-report",
          "rules-since",
          "screenshots");

  /** Without a value. --dry-run is the script's, and has its own message when it gets here. */
  private static final Set<String> ALONE =
      Set.of(
          "dry-run",
          "headed",
          "month",
          "monthly",
          "otp-file",
          "otp-messages",
          "sequential",
          "undo-import");

  static final Set<String> KNOWN = new TreeSet<>();

  static {
    KNOWN.addAll(WITH_VALUE);
    KNOWN.addAll(ALONE);
  }

  /** How many letters a mistyped option may differ by to be recognised. */
  private static final int MAX_TYPOS = 2;

  private Options() {}

  /**
   * What is wrong with the first argument that isn't a known option, if there is one. A value is
   * never shown, as it may be a secret.
   */
  static Optional<String> problem(List<String> args) {
    String valueFor = null;
    for (String arg : args) {
      String written = arg.split("=", 2)[0];
      if (!arg.startsWith("-") && valueFor != null) {
        return refusal(
            "--" + valueFor + " is followed by a space. Write --" + valueFor + "=<value>.");
      }
      if (!arg.startsWith("-")) {
        return refusal("[" + written + "] is not an option.");
      }
      String name = written.replaceFirst("^-+", "");
      if (!arg.startsWith("--") || !KNOWN.contains(written.substring(2))) {
        return refusal("unknown option " + written + "." + suggestion(name));
      }
      valueFor = WITH_VALUE.contains(name) && !arg.contains("=") ? name : null;
    }
    return Optional.empty();
  }

  private static Optional<String> refusal(String problem) {
    String options =
        KNOWN.stream()
            .map(name ->
                "--"
                    + name
                    + (WITH_VALUE.contains(name) ? "=<value>" : "")
                    + (name.equals("dry-run") ? " (with the banktivity-sync script)" : ""))
            .collect(Collectors.joining(", "));
    return Optional.of(problem + " The options are: " + options);
  }

  private static String suggestion(String name) {
    LevenshteinDistance distance = LevenshteinDistance.getDefaultInstance();
    return KNOWN.stream()
        .min(Comparator.comparing(known -> distance.apply(known, name)))
        .filter(known -> distance.apply(known, name) <= MAX_TYPOS)
        .map(known -> " Did you mean --" + known + "?")
        .orElse("");
  }
}
