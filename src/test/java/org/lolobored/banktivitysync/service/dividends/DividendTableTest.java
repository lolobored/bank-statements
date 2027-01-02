package org.lolobored.banktivitysync.service.dividends;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.config.Account;

class DividendTableTest {

  private static final String NUMBER = "0123456789";
  private static final String FUND = "GreatLink Sample Income Fund";
  private static final String METHOD = "0.50%DIRECT CREDIT";
  private static final String PAYMENT = "50.25 SGD21 Dec 2026";
  private static final LocalDate PAID = LocalDate.of(2026, 12, 21);

  private static Account policy(Map<String, String> funds) {
    Account policy = new Account();
    policy.setId(NUMBER);
    policy.setType("investment");
    policy.setBanktivityAccount("life insurance");
    policy.setFunds(funds);
    return policy;
  }

  private static DividendTable.Result read(LocalDate today, DividendRow... rows) {
    return DividendTable.read(policy(Map.of(FUND, "glsif")), List.of(rows), today);
  }

  private static DividendTable.Result read(DividendRow... rows) {
    return read(PAID, rows);
  }

  private static PolicyDividend dividend(String amount) {
    return new PolicyDividend(
        NUMBER, "life insurance", "glsif", new BigDecimal(amount), "SGD", PAID);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "1,050.25 SGD21 Dec 2026",
        "1,050.25 SGD 21 Dec 2026",
        " 1,050.25\n  SGD\n\t21\u00a0Dec\n2026 ",
        "1050.25SGD21Dec2026"
      })
  void aRowIsReadWhateverItsSpacing(String payment) {
    DividendTable.Result result =
        read(new DividendRow("GreatLink  sample Income Fund", METHOD, payment));

    assertThat(result.dividends()).containsExactly(dividend("1050.25"));
    assertThat(result.problems()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.50% DIRECT CREDIT", "0.50%\n Direct\u00a0\nCredit", "DIRECTCREDIT"})
  void aDirectCreditIsRecognisedWhateverItsSpacing(String method) {
    assertThat(read(new DividendRow(FUND, method, PAYMENT)).dividends())
        .containsExactly(dividend("50.25"));
  }

  @Test
  void aReinvestedDividendIsLeftOut() {
    DividendTable.Result result = read(new DividendRow(FUND, "0.50%REINVESTMENT", PAYMENT));

    assertThat(result.dividends()).isEmpty();
    assertThat(result.problems()).isEmpty();
  }

  @Test
  void aRowShownTwiceIsOneDividend() {
    DividendTable.Result result =
        read(
            new DividendRow(FUND, METHOD, PAYMENT),
            new DividendRow(FUND + " ", "0.50% DIRECT CREDIT", "50.25 SGD 21 Dec 2026"));

    assertThat(result.dividends()).containsExactly(dividend("50.25"));
  }

  @Test
  void twoFundsOfOneSymbolAreTwoDividends() {
    DividendTable.Result result =
        DividendTable.read(
            policy(Map.of(FUND, "glsif", "GreatLink Former Fund", "glsif")),
            List.of(
                new DividendRow(FUND, METHOD, PAYMENT),
                new DividendRow("GreatLink Former Fund", METHOD, PAYMENT)),
            PAID);

    assertThat(result.dividends()).containsExactly(dividend("50.25"), dividend("50.25"));
  }

  @Test
  void anUnknownFundIsReportedWhileItsCreditMayCome() {
    DividendRow other = new DividendRow("GreatLink Other Fund", METHOD, PAYMENT);

    for (LocalDate today : List.of(PAID.plusDays(21), PAID.minusDays(7))) {
      DividendTable.Result result = read(today, other);
      assertThat(result.dividends()).isEmpty();
      assertThat(result.problems())
          .singleElement()
          .asString()
          .contains("[GreatLink Other Fund]", "[life insurance]", "50.25 SGD", "2026-12-21");
    }
    assertThat(read(PAID.plusDays(22), other))
        .isEqualTo(new DividendTable.Result(List.of(), List.of()));
  }

  @Test
  void aPartOfAFundsNameIsNotItsName() {
    assertThat(read(new DividendRow(FUND + " II", METHOD, PAYMENT)).problems())
        .singleElement()
        .asString()
        .contains("[" + FUND + " II]");
  }

  @Test
  void aFundWithTwoSymbolsIsNotGuessed() {
    DividendTable.Result result =
        DividendTable.read(
            policy(Map.of(FUND, "glsif", FUND.toUpperCase(), "other")),
            List.of(new DividendRow(FUND, METHOD, PAYMENT)),
            PAID);

    assertThat(result.dividends()).isEmpty();
    assertThat(result.problems()).singleElement().asString().contains("several symbols");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "pending",
        "",
        "50,25 SGD21 Dec 2026",
        "-50.25 SGD21 Dec 2026",
        "0.00 SGD21 Dec 2026",
        "50.25 SGD31 Feb 2026",
        "50.25 SGD21 Dec 2026 (estimated)"
      })
  void aPaymentThatCannotBeReadIsAProblemAndTheOthersAreKept(String payment) {
    DividendTable.Result result =
        read(new DividendRow(FUND, METHOD, payment), new DividendRow(FUND, METHOD, PAYMENT));

    assertThat(result.dividends()).containsExactly(dividend("50.25"));
    assertThat(result.problems())
        .singleElement()
        .asString()
        .contains("[" + FUND + "]", "[life insurance]", "[" + payment + "]");
  }

  @Test
  void thePolicyNumberIsNeverShown() {
    DividendTable.Result result =
        read(
            new DividendRow("Other Fund " + NUMBER, METHOD, PAYMENT),
            new DividendRow(FUND, METHOD, "pending for 0123-456-789"));

    assertThat(result.problems())
        .hasSize(2)
        .allSatisfy(problem -> assertThat(problem).contains("***").doesNotContain("456"));
    assertThat(dividend("50.25").toString())
        .contains("life insurance", "glsif", "50.25", "SGD", "2026-12-21")
        .doesNotContain(NUMBER);
  }
}
