package org.lolobored.banktivitysync.service.sites;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.DefaultApplicationArguments;

class OnlyTest {

  @Test
  void everythingIsWantedWithoutTheOption() {
    assertThat(of("--json=config.json")).isEqualTo(Only.EVERYTHING);
  }

  @Test
  void oneHalfCanBeWanted() {
    assertThat(of("--only=prices")).isEqualTo(Only.PRICES);
    assertThat(of("--only=transactions")).isEqualTo(Only.TRANSACTIONS);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "--only=price",
        "--only=",
        "--only",
        "--only prices",
        "--only=prices --only=transactions"
      })
  void anythingElseIsRefusedWithTheTwoPossibleValues(String commandLine) {
    assertThatThrownBy(() -> of(commandLine.split(" ")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("--only=prices or --only=transactions");
  }

  private static Only of(String... args) {
    return Only.of(new DefaultApplicationArguments(args));
  }
}
