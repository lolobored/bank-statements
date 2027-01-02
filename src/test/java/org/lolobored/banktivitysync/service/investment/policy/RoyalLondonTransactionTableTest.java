package org.lolobored.banktivitysync.service.investment.policy;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;

/** Every name, number and figure here is invented. */
class RoyalLondonTransactionTableTest {

  private static final String NUMBER = "0123456789";
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 2);

  private static RoyalLondonTransactionRow row(
      String date, String fund, String type, String amount, String price, String units) {
    return new RoyalLondonTransactionRow(date, fund, type, amount, price, units);
  }

  private static RoyalLondonTransactionRow ofType(String type) {
    return row("31/12/2026", "Example Growth", type, "30.00", "120.00", "25.000");
  }

  private static PolicyTransactions read(RoyalLondonTransactionRow... rows) {
    Account policy = new Account();
    policy.setId(NUMBER);
    policy.setType("investment");
    policy.setBanktivityAccount("Example Pension");
    policy.setFunds(Map.of("Example Workplace Growth", "OTHER"));
    policy.setTransactionFunds(Map.of("Example Growth", "EXGR"));
    return RoyalLondonTransactionTable.read(policy, List.of(rows), TODAY);
  }

  private static void assertNothing(PolicyTransactions result) {
    assertThat(result.trades()).isEmpty();
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"Regular AMC", "Transfer AMC", "Regular PSA", "Transfer PSA", " regular\u00a0amc"})
  void unitsAddedByTheInsurerAreAReinvestedDividend(String type) {
    PolicyTransactions result = read(ofType(type));

    assertThat(result.trades())
        .singleElement()
        .satisfies(trade -> {
          assertThat(trade.banktivityAccount()).isEqualTo("Example Pension");
          assertThat(trade.kind()).isEqualTo(Kind.REINVESTED_DIVIDEND);
          assertThat(trade.type()).isEqualToIgnoringCase(type.replace('\u00a0', ' ').strip());
          assertThat(trade.symbol()).isEqualTo("EXGR");
          assertThat(trade.date()).isEqualTo("2026-12-31");
          assertThat(trade.units()).isEqualByComparingTo("25");
          // the site's is in pence
          assertThat(trade.price()).isEqualByComparingTo("1.2");
          assertThat(trade.amount()).isEqualTo(new BigDecimal("30.00"));
          assertThat(trade.dateTolerance()).isEqualTo(5);
        });
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    // thousands
    "'1,234.56', 120.00, '1,028.800'",
    // 29.9997 is within the rounding
    "30.00, 93.60, 32.051",
  })
  void figuresThatAgree(String amount, String price, String units) {
    assertThat(
            read(row("31/12/2026", "example growth", "Regular AMC", amount, price, units)).trades())
        .hasSize(1);
  }

  @ParameterizedTest
  @CsvSource({
    "31.00, 120.00, 25.000",
    "30.03, 120.00, 25.000",
    "-30.00, 120.00, -25.000",
    "0.00, 120.00, 0.000",
    "'', 120.00, 25.000",
    "30.00, '', 25.000",
    "30.00, 120.00, ''",
  })
  void figuresThatDisagreeAreAProblem(String amount, String price, String units) {
    PolicyTransactions result =
        read(row("31/12/2026", "Example Growth", "Regular AMC", amount, price, units));

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("figures", "Regular AMC");
  }

  @Test
  void aSwitchIsLeftToTheUser() {
    assertNothing(
        read(
            ofType("Regular Switch"),
            row("17/12/2026", "Example Growth", "Transfer Switch", "-30.00", "120.00", "-25.000")));
  }

  @Test
  void anUnknownTypeIsToCheck() {
    PolicyTransactions result = read(ofType("Transfer SP"));

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).isEmpty();
    assertThat(result.toCheck())
        .containsExactly("Transfer SP of [Example Growth] on 2026-12-31: 30.00");
  }

  @Test
  void anUnknownFundIsAProblemOnce() {
    PolicyTransactions result =
        read(
            row("31/12/2026", "Example New", "Regular AMC", "30.00", "120.00", "25.000"),
            row("17/12/2026", "Example  new", "Regular Switch", "30.00", "120.00", "25.000"),
            ofType("Regular AMC"));

    // the others are still read
    assertThat(result.trades()).hasSize(1);
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems())
        .singleElement()
        .asString()
        .contains("[Example Pension]", "[Example New]", "\"transactionFunds\"");
  }

  @Test
  void aSwitchToAnUnknownFundIsAProblem() {
    assertThat(
            read(row("17/12/2026", "Example New", "Regular Switch", "30.00", "120.00", "25.000"))
                .problems())
        .hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"31/02/2026", "", "12/31/2026", "31 Dec 2026"})
  void aRowWithoutADateIsAProblem(String date) {
    PolicyTransactions result =
        read(row(date, "Example Growth", "Regular AMC", "30.00", "120.00", "25.000"));

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("can't be understood");
  }

  @Test
  void rowsOfMoreThan60DaysAgoAreLeftOut() {
    assertThat(
            read(row("03/11/2026", "Example Growth", "Regular AMC", "30.00", "120.00", "25.000"))
                .trades())
        .hasSize(1);
    assertNothing(
        read(
            row("02/11/2026", "Example Growth", "Regular AMC", "30.00", "120.00", "25.000"),
            row("02/11/2026", "Example Old", "Regular AMC", "30.00", "120.00", "25.000"),
            row("02/11/2026", "Example Growth", "Transfer SP", "30.00", "120.00", "25.000")));
  }

  @Test
  void equalRowsAreDifferentDividends() {
    assertThat(read(ofType("Regular AMC"), ofType("Regular AMC")).trades()).hasSize(2);
  }

  @Test
  void thePolicyNumberIsNeverShown() {
    PolicyTransactions result =
        read(
            row(NUMBER, NUMBER, NUMBER, NUMBER, NUMBER, NUMBER),
            row("31/12/2026", "Fund " + NUMBER, "Regular AMC", "1", "1", "1"),
            row("31/12/2026", "Example Growth", "Type " + NUMBER, NUMBER, "1", "1"),
            row("31/12/2026", "Example Growth", "Regular AMC", NUMBER, "1", "1"));

    assertThat(result.problems()).hasSize(3);
    assertThat(result.toCheck()).hasSize(1);
    assertThat(result.problems() + "" + result.toCheck()).doesNotContain(NUMBER);
  }
}
