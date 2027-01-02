package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class OptionsTest {

  /** A good value of each option that doesn't take just any. */
  private static final Map<String, String> CHECKED =
      Map.of("browser", "Firefox", "date", "2027-01-31", "days", "30");

  @Test
  void everyKnownOptionIsAcceptedAsItIsMeant() {
    assertThat(Options.KNOWN).containsKeys("json", "headed");
    Options.KNOWN.forEach((option, value) -> {
      if (option.equals("dry-run")) return;
      String given = CHECKED.getOrDefault(option, "a folder/with = signs");
      String written = "--" + option + (value.isEmpty() ? "" : "=" + given);
      assertThat(problem(written)).as(option).isEmpty();
    });
    assertThat(problem()).isEmpty();
  }

  @Test
  void anOptionWithoutAValueIsRefusedWithAny() {
    Options.KNOWN.forEach((option, value) -> {
      if (!value.isEmpty() || option.equals("dry-run")) return;
      for (String given : List.of("=false", "=true", "=", ":x")) {
        assertThat(problem("--" + option + given))
            .startsWith("--" + option + " takes no value")
            .doesNotContain("--" + option + given);
      }
    });
    assertThat(problem("--undo-import=false")).contains("takes no value");
  }

  @Test
  void anOptionThatNeedsAValueIsRefusedWithoutOne() {
    Options.KNOWN.forEach((option, value) -> {
      if (value.isEmpty()) return;
      for (String given : List.of("", "=", "= ")) {
        assertThat(problem("--" + option + given))
            .startsWith("--" + option + " needs a value: --" + option + "=" + value);
      }
    });
    assertThat(problem("--only")).contains("--only=prices or --only=transactions");
  }

  @Test
  void anOptionGivenTwiceIsRefused() {
    for (String again : List.of("--json=hunter2", "--json=test.json")) {
      assertThat(problem("--json=test.json", "--headed", again))
          .startsWith("--json is given more than once")
          .doesNotContain("hunter2", "test.json");
    }
    assertThat(problem("--otp-messages", "--otp-messages"))
        .startsWith("--otp-messages is given more than once");
  }

  @ParameterizedTest
  @ValueSource(strings = {"chrome", "SAFARI", " firefox "})
  void everyBrowserIsAccepted(String name) {
    assertThat(problem("--browser=" + name)).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "--browser=opera, '--browser has to be chrome, firefox or safari'",
    "--days=ten, '--days has to be a whole number of days, such as --days=30'",
    "--days=-3, '--days has to be a whole number of days, such as --days=30'",
    "--days=1.5, '--days has to be a whole number of days, such as --days=30'",
    "--days=99999999999, '--days has to be a whole number of days, such as --days=30'",
    "--date=01/02/2027, '--date has to be a real date: --date=<yyyy-MM-dd>'",
    "--date=2027-02-30, '--date has to be a real date: --date=<yyyy-MM-dd>'"
  })
  void aWrongValueIsRefusedInOneSentence(String option, String sentence) {
    assertThat(problem(option)).isEqualTo(sentence);
  }

  @Test
  void theScriptsDryRunOptionHasItsOwnMessage() {
    for (String form : List.of("--dry-run", "--dry-run=true", "--dry-run=")) {
      assertThat(problem(form))
          .contains("--dry-run is an option of the banktivity-sync script", "--import-plan=<file>");
    }
  }

  @ParameterizedTest
  @CsvSource({
    "--dry-runn, --dry-run",
    "-dry-run, --dry-run",
    "--Only=prices, --only",
    "--undo-imports, --undo-import"
  })
  void aMistypedOptionIsNamedWithTheOneItLooksLike(String typed, String meant) {
    assertThat(problem(typed))
        .startsWith("unknown option " + typed.replaceAll("=.*", ""))
        .contains("Did you mean " + meant + "?")
        .contains("--json", "--sequential");
  }

  @Test
  void anOptionUnlikeAnyOtherGetsNoSuggestion() {
    assertThat(problem("--something-else")).contains("--something-else").doesNotContain("Did you");
  }

  @Test
  void aWordThatIsNoOptionIsToldByItsPosition() {
    assertThat(problem("hunter2")).startsWith("argument 1 is not an option");
    assertThat(problem("--json=a", "--otp-messages", "hunter2"))
        .startsWith("argument 3, after --otp-messages, is not an option")
        .doesNotContain("hunter2");
  }

  @Test
  void aValueAfterASpaceIsToldByItsOption() {
    assertThat(problem("--json=a", "--only", "hunter2"))
        .startsWith("--only needs a value: --only=prices or --only=transactions")
        .doesNotContain("hunter2");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--password=hunter2",
        "--password:hunter2",
        "--password.hunter2",
        "--password hunter2",
        "-password=hunter2",
        "password=hunter2",
        "password:hunter2",
        "--=hunter2",
        "-- hunter2",
        "=hunter2",
        "--json hunter2",
        "--json:hunter2",
        "--headed=hunter2",
        "--headed hunter2",
        "--dry-run=hunter2",
        "--browser=hunter2",
        "--days=hunter2",
        "--date=hunter2"
      })
  void aValueIsNeverShown(String commandLine) {
    assertThat(problem(commandLine.split(" "))).isNotEmpty().doesNotContain("hunter2");
  }

  /** Only sees names written as text in the call, as all of them are. */
  @Test
  void everyOptionTheCodeReadsIsKnownAndTheReverse() throws Exception {
    Set<String> read = new TreeSet<>();
    try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
      for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
        read.addAll(
            found("(?:containsOption|getOptionValues)\\(\\s*\"([^\"]+)\"", Files.readString(file)));
      }
    }

    // refused before anything reads it
    read.add("dry-run");

    assertThat(Options.KNOWN.keySet()).containsExactlyInAnyOrderElementsOf(read);
  }

  @Test
  void everyOptionTheScriptPassesIsKnown() throws Exception {
    String passing =
        Files.readAllLines(Path.of("banktivity-sync")).stream()
            .filter(line -> line.startsWith("java -jar") || line.contains("ARGS+=(\"--"))
            .collect(Collectors.joining("\n"));

    assertThat(found("--([a-z-]+)", passing))
        .contains("json", "otp-messages", "import-plan", "dedup-report")
        .isSubsetOf(Options.KNOWN.keySet())
        .doesNotContain("dry-run");
  }

  private static Set<String> found(String regex, String text) {
    return Pattern.compile(regex)
        .matcher(text)
        .results()
        .map((MatchResult match) -> match.group(1))
        .collect(Collectors.toSet());
  }

  private static String problem(String... args) {
    return Options.problem(List.of(args)).orElse("");
  }
}
