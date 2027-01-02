package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

  @Test
  void everyKnownOptionIsAccepted() {
    assertThat(Options.KNOWN).isNotEmpty();
    for (String option : Options.KNOWN) {
      assertThat(problem("--" + option)).as(option).isEmpty();
      assertThat(problem("--" + option + "=value")).as(option).isEmpty();
    }
    assertThat(problem()).isEmpty();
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
  void aWordThatIsNoOptionIsNamed() {
    assertThat(problem("prices")).contains("[prices]", "--only");
    // the script puts --otp-messages, which takes no value, before the user's options
    assertThat(problem("--otp-messages", "prices")).contains("[prices]");
  }

  @Test
  void aValueAfterASpaceIsToldByItsOption() {
    assertThat(problem("--only", "prices")).contains("--only=<value>").doesNotContain("[prices]");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--password=hunter2",
        "--password hunter2",
        "-password=hunter2",
        "password=hunter2",
        "--json hunter2"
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

    assertThat(Options.KNOWN).containsExactlyInAnyOrderElementsOf(read);
  }

  @Test
  void everyOptionTheScriptPassesIsKnown() throws Exception {
    String passing =
        Files.readAllLines(Path.of("banktivity-sync")).stream()
            .filter(line -> line.startsWith("java -jar") || line.contains("ARGS+=(\"--"))
            .collect(Collectors.joining("\n"));

    assertThat(found("--([a-z-]+)", passing))
        .contains("json", "otp-messages", "import-plan", "dedup-report")
        .isSubsetOf(Options.KNOWN)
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
