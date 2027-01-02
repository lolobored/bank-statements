package org.lolobored.banktivitysync;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The banktivity-sync script, with stand-ins for every program it calls. */
class LauncherScriptTest {

  private record Run(int code, String output, List<String> calls) {}

  @TempDir Path temp;
  private Path programs;
  private Path script;
  private Path open;

  @BeforeEach
  void setUp() throws IOException {
    programs = Files.createDirectories(temp.resolve("programs"));
    script = Files.createDirectories(temp.resolve("app")).resolve("banktivity-sync");
    Files.copy(Path.of("banktivity-sync"), script);
    Files.createFile(temp.resolve("app/banktivity-sync-2027.1.1.jar"));
    // holds how many more times Banktivity is seen open once it was asked to quit
    open = temp.resolve("open");
    program("gh", "exit 1");
    program("bw", "echo '{\"status\":\"unlocked\"}'");
    program("sleep", "exit 0");
    program(
        "pgrep",
        """
        [ -f "$T/open" ] || exit 1
        [ -f "$T/quitting" ] || exit 0
        left=$(cat "$T/open")
        if [ "$left" -le 0 ]; then rm "$T/open"; exit 1; fi
        echo $((left - 1)) > "$T/open"
        """);
    program("osascript", "echo quit >> \"$T/calls\"; touch \"$T/quitting\"");
    program("open", "echo \"open $2\" >> \"$T/calls\"");
    java("exit 0");
  }

  private void program(String name, String body) throws IOException {
    Path file = programs.resolve(name);
    Files.writeString(file, "#!/bin/bash\nT=\"" + temp + "\"\n" + body + "\n");
    assertThat(file.toFile().setExecutable(true)).isTrue();
  }

  private void java(String ending) throws IOException {
    program(
        "java",
        "[ -f \"$T/open\" ] && echo 'java, Banktivity open' >> \"$T/calls\""
            + " || echo java >> \"$T/calls\"\n"
            + ending);
  }

  private Run run(String... options) throws Exception {
    List<String> command = new ArrayList<>(List.of("bash", script.toString()));
    command.addAll(List.of(options));
    Path output = temp.resolve("output");
    ProcessBuilder builder =
        new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
    builder.environment().put("HOME", temp.toString());
    builder.environment().put("PATH", programs + ":/usr/bin:/bin");
    Process process = builder.start();
    assertThat(process.waitFor(30, TimeUnit.SECONDS)).isTrue();
    Path calls = temp.resolve("calls");
    return new Run(
        process.exitValue(),
        Files.readString(output),
        Files.exists(calls) ? Files.readAllLines(calls) : List.of());
  }

  private static final String OPENED = "open com.iggsoftware.banktivity";

  @Test
  void banktivityIsGoneBeforeTheRunAndOpenedAfter() throws Exception {
    Files.writeString(open, "20");

    Run run = run();

    assertThat(run.calls()).containsExactly("quit", "java", OPENED);
    assertThat(run.code()).isZero();
  }

  @Test
  void banktivityIsOpenedEvenIfItWasClosed() throws Exception {
    assertThat(run("--undo-import").calls()).containsExactly("java", OPENED);
  }

  @Test
  void aFailedRunOpensBanktivityAndKeepsItsExitCode() throws Exception {
    java("exit 3");

    Run run = run("--only=prices");

    assertThat(run.calls()).containsExactly("java", OPENED);
    assertThat(run.code()).isEqualTo(3);
  }

  @Test
  void anInterruptedRunOpensBanktivity() throws Exception {
    java("kill -INT $PPID; sleep 1; exit 130");

    assertThat(run().calls()).containsExactly("java", OPENED);
  }

  @Test
  void aRunThatOnlyReadsLeavesBanktivityAlone() throws Exception {
    Files.writeString(open, "0");

    assertThat(run("--dry-run").calls()).containsExactly("java, Banktivity open");
    assertThat(run("--rules-report=r.md").calls()).doesNotContain("quit", OPENED);
  }

  @Test
  void nothingIsDoneIfBanktivityStaysOpen() throws Exception {
    Files.writeString(open, "100000");

    Run run = run();

    assertThat(run.calls()).containsExactly("quit");
    assertThat(run.code()).isEqualTo(1);
    assertThat(run.output()).contains("still open after 180 seconds");
  }

  @Test
  void nothingIsDoneIfBanktivityCannotBeAsked() throws Exception {
    Files.writeString(open, "0");
    program("osascript", "exit 1");

    Run run = run();

    assertThat(run.calls()).isEmpty();
    assertThat(run.code()).isEqualTo(1);
    assertThat(run.output()).contains("Automation");
  }
}
