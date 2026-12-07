package org.lolobored.bankstatements.utils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Builds the user-agent a regular (non-headless) Chrome would send. Headless Chrome advertises
 * itself as "HeadlessChrome", which bot protections such as Akamai answer with "Access Denied".
 * Chrome's reduced user-agent only exposes the major version and a frozen platform token, so the
 * string can be rebuilt from the installed browser's major version.
 */
public final class ChromeUserAgent {

  private static final Logger logger = LoggerFactory.getLogger(ChromeUserAgent.class);

  private static final Pattern VERSION = Pattern.compile("(\\d+)\\.\\d+\\.\\d+\\.\\d+");

  private static final List<String> CHROME_BINARIES =
      List.of(
          "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
          "google-chrome",
          "google-chrome-stable");

  private ChromeUserAgent() {}

  /** Regular Chrome user-agent for the locally installed Chrome, if its version can be read. */
  public static Optional<String> detect() {
    return detectInstalledMajorVersion()
        .map(major -> forMajorVersion(major, System.getProperty("os.name", "")));
  }

  public static String forMajorVersion(String majorVersion, String osName) {
    return "Mozilla/5.0 ("
        + platformToken(osName)
        + ") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"
        + majorVersion
        + ".0.0.0 Safari/537.36";
  }

  public static Optional<String> parseMajorVersion(String versionOutput) {
    if (versionOutput == null) return Optional.empty();
    Matcher m = VERSION.matcher(versionOutput);
    return m.find() ? Optional.of(m.group(1)) : Optional.empty();
  }

  static String platformToken(String osName) {
    String os = osName.toLowerCase();
    if (os.contains("mac")) return "Macintosh; Intel Mac OS X 10_15_7";
    if (os.contains("win")) return "Windows NT 10.0; Win64; x64";
    return "X11; Linux x86_64";
  }

  private static Optional<String> detectInstalledMajorVersion() {
    for (String binary : CHROME_BINARIES) {
      try {
        Process process = new ProcessBuilder(binary, "--version").redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
          process.destroyForcibly();
          continue;
        }
        Optional<String> major = parseMajorVersion(output);
        if (major.isPresent()) return major;
      } catch (Exception e) {
        logger.debug("Could not read Chrome version from [{}]: {}", binary, e.getMessage());
      }
    }
    return Optional.empty();
  }
}
