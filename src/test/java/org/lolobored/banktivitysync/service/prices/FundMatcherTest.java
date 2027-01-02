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

  private static FundMatcher.Result match(FundRow... rows) {
    return FundMatcher.match(FUNDS, List.of(rows), DAY);
  }

  private static FundPrice exampleGrowth(String price) {
    return new FundPrice("exgr", "Example Growth", new BigDecimal(price), DAY);
  }

  private static Map<String, String> funds(String... namesAndSymbols) {
    Map<String, String> funds = new LinkedHashMap<>();
    for (int i = 0; i < namesAndSymbols.length; i += 2) {
      funds.put(namesAndSymbols[i], namesAndSymbols[i + 1]);
    }
    return funds;
  }

  @Test
  void namesAreComparedWithoutRegardToCaseAndSpacing() {
    FundMatcher.Result result = match(row("EXAMPLE \u00a0growth ", "1.5"));

    assertThat(result.prices()).containsExactly(exampleGrowth("1.5"));
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aNameThatIsOnlyAPartOfTheSitesIsNotFound() {
    FundMatcher.Result result = match(row("Example Bond", "2"), row("RLP Example Growth", "1.5"));

    assertThat(result.prices()).isEmpty();
    // the names that contain the configured one first, to copy the full name from
    assertThat(result.problems())
        .containsExactly(
            "fund [Example Growth] is not on the page, which shows [RLP Example Growth],"
                + " [Example Bond]");
  }

  @Test
  void aLongerNameIsAnotherFund() {
    FundMatcher.Result result =
        FundMatcher.match(
            funds("Example Growth", "exgr", "Example Growth Plus", "exgp"),
            List.of(row("Example Growth Plus", "2")),
            DAY);

    assertThat(result.prices())
        .containsExactly(new FundPrice("exgp", "Example Growth Plus", new BigDecimal("2"), DAY));
    assertThat(result.problems()).singleElement().asString().contains("[Example Growth] is not");
  }

  @Test
  void twoSymbolsUnderOneNameHaveNoPrice() {
    List<FundRow> rows = List.of(row("Example Growth", "2"));
    for (Map<String, String> funds :
        List.of(
            funds("Example Growth", "exgr", "example  GROWTH", "exgp"),
            funds("example  GROWTH", "exgp", "Example Growth", "exgr"))) {
      FundMatcher.Result result = FundMatcher.match(funds, rows, DAY);

      assertThat(result.prices()).isEmpty();
      assertThat(result.problems())
          .singleElement()
          .asString()
          .contains("[Example Growth]", "[example  GROWTH]");
    }
  }

  @Test
  void oneSymbolUnderTwoSpellingsIsNoConflict() {
    FundMatcher.Result result =
        FundMatcher.match(
            funds("Example Growth", "exgr", "example  GROWTH", "EXGR"),
            List.of(row("Example Growth", "2")),
            DAY);

    assertThat(result.prices()).hasSize(2);
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aMissingFundIsListedOnceForEachName() {
    FundMatcher.Result result = match(row("Example Bond", "2"), row("Example Bond", "3"));

    assertThat(result.problems())
        .containsExactly("fund [Example Growth] is not on the page, which shows [Example Bond]");
  }

  @Test
  void theSameRowTwiceIsOnePrice() {
    FundMatcher.Result result = match(row("Example Growth", "1.5"), row("Example Growth", "1.50"));

    assertThat(result.prices()).hasSize(1);
    assertThat(result.prices().get(0).price()).isEqualByComparingTo("1.5");
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void oneNameWithTwoPricesIsNeverAGuess() {
    FundMatcher.Result result = match(row("Example Growth", "1.5"), row("Example Growth", "2"));

    assertThat(result.prices()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("Example Growth");
  }

  @Test
  void aFundWithoutAPriceIsAProblem() {
    for (String price : new String[] {null, "0", "0.000000"}) {
      FundMatcher.Result result = match(row("Example Growth", price));

      assertThat(result.prices()).isEmpty();
      assertThat(result.problems()).singleElement().asString().contains("has no price");
    }
  }

  @Test
  void theOtherFundsAreReadWhenOneIsMissing() {
    FundMatcher.Result result =
        FundMatcher.match(
            funds("Example Growth", "exgr", "Example Bond", "exbd"),
            List.of(row("Example Bond", "2")),
            DAY);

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
