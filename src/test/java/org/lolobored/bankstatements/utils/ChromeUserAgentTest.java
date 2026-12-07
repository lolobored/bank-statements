package org.lolobored.bankstatements.utils;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ChromeUserAgentTest {

  @Test
  void parsesMajorVersionFromChromeVersionOutput() {
    assertThat(ChromeUserAgent.parseMajorVersion("Google Chrome 158.0.8127.108 \n"))
        .contains("158");
    assertThat(ChromeUserAgent.parseMajorVersion("Chromium 131.0.6778.85 snap")).contains("131");
  }

  @Test
  void unparseableVersionOutputIsEmpty() {
    assertThat(ChromeUserAgent.parseMajorVersion("command not found")).isEmpty();
    assertThat(ChromeUserAgent.parseMajorVersion(null)).isEmpty();
  }

  @Test
  void buildsReducedMacUserAgentWithoutHeadlessMarker() {
    assertThat(ChromeUserAgent.forMajorVersion("158", "Mac OS X"))
        .isEqualTo(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36"
                + " (KHTML, like Gecko) Chrome/158.0.0.0 Safari/537.36")
        .doesNotContain("Headless");
  }

  @Test
  void usesPlatformTokenMatchingTheOs() {
    assertThat(ChromeUserAgent.forMajorVersion("158", "Windows 11"))
        .contains("(Windows NT 10.0; Win64; x64)");
    assertThat(ChromeUserAgent.forMajorVersion("158", "Linux")).contains("(X11; Linux x86_64)");
  }
}
