package org.lolobored.banktivitysync.service.prices;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FundMatcherTest {

  private static final LocalDate DAY = LocalDate.of(2026, 12, 30);
  private static final Map<String, String> FUNDS = Map.of("Example Growth", "exgr");

  private static FundRow row(String name, String price) {
    return new FundRow(name, price == null ? null : new BigDecimal(price));
  }

  private static FundMatcher.Result match(boolean partial, FundRow... rows) {
    return FundMatcher.match(FUNDS, List.of(rows), partial, DAY);
  }

  private static FundPrice exampleGrowth(String price) {
    return new FundPrice("exgr", "Example Growth", new BigDecimal(price), DAY);
  }

  @Test
  void namesAreComparedWithoutRegardToCaseAndSpacing() {
    FundMatcher.Result result = match(false, row("EXAMPLE \u00a0growth ", "1.5"));

    assertThat(result.prices()).containsExactly(exampleGrowth("1.5"));
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aNameContainedInTheSitesIsAcceptedWhenPartial() {
    assertThat(match(true, row("RLP Example Growth", "1.5")).prices())
        .containsExactly(exampleGrowth("1.5"));
  }

  @Test
  void aMissingFundIsAProblemNamingWhatThePageShows() {
    FundMatcher.Result result =
        match(false, row("RLP Example Growth", "1.5"), row("Example Bond", "2"));

    assertThat(result.prices()).isEmpty();
    assertThat(result.problems())
        .singleElement()
        .asString()
        .contains("[Example Growth]", "[RLP Example Growth]", "[Example Bond]");
  }

  @Test
  void anExactNameWinsOverAPartialOne() {
    FundMatcher.Result result =
        match(true, row("Example Growth Plus", "2"), row("Example Growth", "1.5"));

    assertThat(result.prices()).containsExactly(exampleGrowth("1.5"));
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aNameMatchingSeveralFundsIsNeverAGuess() {
    FundMatcher.Result result =
        match(true, row("A Example Growth", "1.5"), row("B Example Growth", "2"));

    assertThat(result.prices()).isEmpty();
    assertThat(result.problems())
        .singleElement()
        .asString()
        .contains("[A Example Growth]", "[B Example Growth]");
  }

  @Test
  void theSameRowTwiceIsOnePrice() {
    FundMatcher.Result result =
        match(false, row("Example Growth", "1.5"), row("Example Growth", "1.50"));

    assertThat(result.prices()).hasSize(1);
    assertThat(result.prices().get(0).price()).isEqualByComparingTo("1.5");
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void oneNameWithTwoPricesIsNeverAGuess() {
    FundMatcher.Result result =
        match(false, row("Example Growth", "1.5"), row("Example Growth", "2"));

    assertThat(result.prices()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("Example Growth");
  }

  @Test
  void aFundWithoutAPriceIsAProblem() {
    for (String price : new String[] {null, "0", "0.000000"}) {
      FundMatcher.Result result = match(false, row("Example Growth", price));

      assertThat(result.prices()).isEmpty();
      assertThat(result.problems()).singleElement().asString().contains("[Example Growth]");
    }
  }

  @Test
  void theOtherFundsAreReadWhenOneIsMissing() {
    Map<String, String> funds = new LinkedHashMap<>();
    funds.put("Example Growth", "exgr");
    funds.put("Example Bond", "exbd");

    FundMatcher.Result result =
        FundMatcher.match(funds, List.of(row("Example Bond", "2")), false, DAY);

    assertThat(result.prices())
        .containsExactly(new FundPrice("exbd", "Example Bond", new BigDecimal("2"), DAY));
    assertThat(result.problems()).singleElement().asString().contains("[Example Growth]");
  }

  @Test
  void pricesAreReadWithThousandsSeparators() {
    assertThat(FundMatcher.price("1,234.50")).isEqualByComparingTo("1234.50");
  }

  @Test
  void whatIsNotANumberIsNoPrice() {
    for (String text : new String[] {"-", "N/A", "", null}) {
      assertThat(FundMatcher.price(text)).isNull();
    }
  }
}
