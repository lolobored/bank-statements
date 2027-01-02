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

class FundTransactionTableTest {

  private static final String NUMBER = "0123456789";
  private static final String FUND = "Example Income Fund";
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 2);

  private static final FundTransactionRow FEE =
      row("10001-Policy Fee--" + FUND, "14 Dec 2026", "1.250 SGD40.00", "50.00 SGD");

  private static FundTransactionRow row(String type, String date, String units, String amount) {
    return new FundTransactionRow(0, type, date, units, amount);
  }

  private static FundTransactionRow in(int table, FundTransactionRow row) {
    return new FundTransactionRow(
        table, row.typeAndFund(), row.date(), row.priceAndUnits(), row.amount());
  }

  private static Account policy(Map<String, String> funds) {
    Account policy = new Account();
    policy.setId(NUMBER);
    policy.setType("investment");
    policy.setBanktivityAccount("Example Policy");
    policy.setFunds(funds);
    return policy;
  }

  private static FundTransactionTable.Result read(FundTransactionRow... rows) {
    return FundTransactionTable.read(policy(Map.of(FUND, "EXIN")), List.of(rows), TODAY);
  }

  private static PolicyTrade trade(
      Kind kind, String type, int day, String units, String price, String amount) {
    return new PolicyTrade(
        "Example Policy",
        kind,
        type,
        "EXIN",
        LocalDate.of(2026, 12, day),
        new BigDecimal(units),
        new BigDecimal(price),
        new BigDecimal(amount),
        5);
  }

  private static void assertNothing(FundTransactionTable.Result result) {
    assertThat(result.trades()).isEmpty();
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aFeeIsReadWhenTheTextsTouch() {
    FundTransactionTable.Result result = read(FEE);

    assertThat(result.trades())
        .containsExactly(trade(Kind.FEE, "Policy Fee", 14, "40.00", "1.250", "50.00"));
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aPurchaseIsReadWithThousandsAndLineBreaks() {
    FundTransactionTable.Result result =
        read(
            row(
                "10001-Net Investment\u00a0Premium--\n   example  Income Fund",
                "16 Dec\n2026",
                "1.250 SGD\n 1,600.00",
                "2,000.00 SGD"));

    assertThat(result.trades())
        .containsExactly(
            trade(Kind.PURCHASE, "Net Investment Premium", 16, "1600.00", "1.250", "2000.00"));
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void unitsAreRoundedSoTheyCanBeSlightlyOff() {
    FundTransactionTable.Result result =
        read(
            row(
                "10001-Net Investment Premium--" + FUND,
                "16 Dec 2026",
                "0.830 SGD2,409.64",
                "2,000.00 SGD"));

    assertThat(result.trades()).hasSize(1);
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aWelcomeBonusIsLeftToTheUser() {
    assertNothing(
        read(row("10001-Welcome Bonus--" + FUND, "16 Dec 2026", "1.250 SGD480.00", "600.00 SGD")));
  }

  @Test
  void anUnknownTypeIsToCheck() {
    FundTransactionTable.Result result =
        read(row("10001-Fund Switch--" + FUND, "16 Dec 2026", "1.250 SGD480.00", "600.00 SGD"));

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).isEmpty();
    assertThat(result.toCheck())
        .singleElement()
        .asString()
        .contains("Fund Switch", FUND, "2026-12-16", "600.00 SGD");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // the figures disagree
        "10001-Policy Fee--Example Income Fund | 14 Dec 2026 | 1.250 SGD40.00 | 60.00 SGD",
        "10001-Policy Fee--Example Income Fund | 14 Dec 2026 | 1.250 SGD40.00 | 50.00 USD",
        "10001-Policy Fee--Example Income Fund | 31 Feb 2026 | 1.250 SGD40.00 | 50.00 SGD",
        "10001-Policy Fee--Example Income Fund | 14 Dec 2026 | 1.250 SGD | 50.00 SGD",
        "10001-Policy Fee--Example Income Fund | 14 Dec 2026 | 1.250 SGD0.00 | 0.00 SGD",
        "10001-Policy Fee--Example Income Fund | 14 Dec 2026 | 1.250 SGD40.00 | ''",
        "10001-Policy Fee--Example Income Fund | '' | 1.250 SGD40.00 | 50.00 SGD",
        "10001-Policy Fee Example Income Fund | 14 Dec 2026 | 1.250 SGD40.00 | 50.00 SGD",
        "'' | 14 Dec 2026 | 1.250 SGD40.00 | 50.00 SGD",
        // not configured
        "10001-Policy Fee--Example Growth Fund | 14 Dec 2026 | 1.250 SGD40.00 | 50.00 SGD",
      })
  void whatCannotBeReadIsAProblem(String type, String date, String units, String amount) {
    FundTransactionTable.Result result = read(row(type, date, units, amount), FEE);

    assertThat(result.trades()).hasSize(1);
    assertThat(result.toCheck()).isEmpty();
    assertThat(result.problems()).hasSize(1);
  }

  @Test
  void aFundWithSeveralSymbolsIsAProblem() {
    FundTransactionTable.Result result =
        FundTransactionTable.read(
            policy(Map.of(FUND, "EXIN", "EXAMPLE INCOME FUND", "OTHER")), List.of(FEE), TODAY);

    assertThat(result.trades()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("several symbols");
  }

  @Test
  void onlyTheLast60DaysAreRead() {
    String type = "10001-Policy Fee--" + FUND;

    assertThat(read(row(type, "3 Nov 2026", "1.250 SGD40.00", "50.00 SGD")).trades()).hasSize(1);
    assertNothing(read(row(type, "2 Nov 2026", "1.250 SGD40.00", "50.00 SGD")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"10001-Fund Switch--Example Income Fund", "10001-Policy Fee--Example Growth Fund"})
  void anOldRowIsNeverReported(String type) {
    assertNothing(read(row(type, "2 Nov 2026", "1.250 SGD40.00", "60.00 SGD")));
  }

  @Test
  void aTableShownTwiceIsReadOnce() {
    FundTransactionRow bonusFee =
        row("10001-Policy Fee--" + FUND, "15 Dec 2026", "1.250 SGD8.00", "10.00 SGD");

    assertThat(read(FEE, bonusFee, in(1, FEE), in(1, bonusFee)).trades()).hasSize(2);
    // any number of times
    assertThat(
            read(FEE, bonusFee, in(1, FEE), in(1, bonusFee), in(2, FEE), in(2, bonusFee)).trades())
        .hasSize(2);
    // or not wholly there yet, whichever comes first
    assertThat(read(FEE, bonusFee, in(1, FEE)).trades()).hasSize(2);
    assertThat(read(FEE, in(1, FEE), in(1, bonusFee)).trades()).hasSize(2);
  }

  @Test
  void aTableShownAgainWithOtherSpacesIsReadOnce() {
    FundTransactionRow spaced =
        row("10001-Policy Fee-- " + FUND, "14  Dec 2026", "1.250 SGD 40.00", "50.00\nSGD");

    assertThat(read(FEE, in(1, spaced)).trades()).hasSize(1);
  }

  @Test
  void equalRowsOfATableShownTwiceAreAllRead() {
    assertThat(read(FEE, FEE, in(1, FEE), in(1, FEE)).trades()).hasSize(2);
  }

  @Test
  void equalRowsOfOneTableAreAllRead() {
    FundTransactionRow other =
        row("10001-Policy Fee--" + FUND, "15 Dec 2026", "1.250 SGD8.00", "10.00 SGD");

    assertThat(read(FEE, FEE, other).trades()).hasSize(3);
  }

  @Test
  void thePolicyNumberIsNeverShown() {
    FundTransactionTable.Result result =
        read(
            row("1-Fund Switch--Fund " + NUMBER, "16 Dec 2026", "1.250 SGD480.00", NUMBER),
            row("1-Policy Fee--Fund " + NUMBER, "16 Dec 2026", "1.250 SGD40.00", "50.00 SGD"),
            row(NUMBER, NUMBER, NUMBER, NUMBER));

    assertThat(result.toCheck()).hasSize(1);
    assertThat(result.problems()).hasSize(2);
    assertThat(result.toString()).doesNotContain(NUMBER);
  }
}
