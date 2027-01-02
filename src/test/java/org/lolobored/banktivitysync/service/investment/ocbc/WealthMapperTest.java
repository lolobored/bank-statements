package org.lolobored.banktivitysync.service.investment.ocbc;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Categorised;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Dividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Sell;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry.Transfer;

/** Every reference, fund and figure here is invented. */
class WealthMapperTest {

  private static final LocalDate FROM = LocalDate.parse("2027-01-01");
  private static final String DAY = "2027-01-15";
  private static final Map<String, String> FUNDS = Map.of("Example Income Fund", "EXMPL");

  @Test
  void dividend() {
    var result = map(cash("REF1", DAY, "Dividends", "Example  INCOME Fund", "12.34"));

    assertThat(result.entries())
        .containsExactly(new Dividend("REF1", LocalDate.parse(DAY), dec("12.34"), "EXMPL"));
    assertThat(result.toReport()).isEmpty();
  }

  @Test
  void theTwoRowsOfASaleBecomeOneWithItsFee() {
    var result =
        map(
            cash("REF2", DAY, "Securities Sale", null, "995.00"),
            sell("REF2", DAY, "-100", "10.0000"));

    assertThat(result.entries())
        .containsExactly(
            new Sell(
                "REF2",
                LocalDate.parse(DAY),
                dec("995.00"),
                "EXMPL",
                dec("100"),
                dec("10.0000"),
                dec("5.00")));
  }

  @Test
  void aPriceRoundedDownIsNotANegativeFee() {
    var result =
        map(
            sell("REF2", DAY, "1000", "10.0000"),
            cash("REF2", DAY, "Securities Sale", null, "10000.04"));

    assertThat(result.entries())
        .singleElement()
        .satisfies(e -> assertThat(((Sell) e).fee()).isEqualByComparingTo("0"));
  }

  @Test
  void salesThatDoNotAddUpAreReported() {
    assertReported(sell("REF2", DAY, "100", "10"));
    assertReported(cash("REF2", DAY, "Securities Sale", null, "995"));
    assertReported(
        sell("REF2", DAY, "100", "10"), cash("REF3", DAY, "Securities Sale", null, "995"));
    assertReported(
        sell("REF2", DAY, "100", "10"), cash("REF2", DAY, "Securities Sale", null, "1005"));
    assertReported(
        sell("REF2", DAY, "100", "10"), cash("REF2", "2027-01-16", "Securities Sale", null, "995"));
    assertReported(
        sell("REF2", DAY, "100", "10"),
        sell("REF2", DAY, "100", "10"),
        cash("REF2", DAY, "Securities Sale", null, "1990"));
  }

  @Test
  void aTransferIsLeftToBePaired() {
    assertThat(map(cash("REF4", DAY, "Transfer", null, "-50")).entries())
        .containsExactly(new Transfer("REF4", "Transfer", LocalDate.parse(DAY), dec("-50"), null));
  }

  @Test
  void theRowsOfALoanShareAReference() {
    var result =
        map(
            cash("REF5", DAY, "Int-Pmt on Loan", null, "-3.21"),
            cash("REF5", DAY, "Redemption Fee", null, "-1.50"),
            cash("REF5", DAY, "Loan Principal Repayment", null, "-400"));

    LocalDate day = LocalDate.parse(DAY);
    assertThat(result.entries())
        .containsExactly(
            new Categorised(
                "REF5", "Int-Pmt on Loan", day, dec("-3.21"), "Investment loan interest"),
            new Categorised("REF5", "Redemption Fee", day, dec("-1.50"), "Fees"),
            new Transfer("REF5", "Loan Principal Repayment", day, dec("-400"), "ocbc loan"));
  }

  @Test
  void aRenewalIsIgnoredButNotItsInterest() {
    var result =
        map(
            cash("REF6", DAY, "Loan Principal Repayment", null, "-400.00"),
            cash("REF6", DAY, "Int-Pmt on Loan", null, "-3.21"),
            cash("REF7", DAY, "Loan Drawdown", null, "400"));

    assertThat(result.renewals()).hasSize(2);
    assertThat(result.entries()).singleElement().isInstanceOf(Categorised.class);
  }

  @Test
  void theLoansOwnRowsAreIgnoredOnlyBesideTheCash() {
    var result =
        map(
            cash("REF5", DAY, "- Reimbursement of Capital", null, "400"),
            cash("REF5", DAY, "Loan Principal Repayment", null, "-400"),
            cash("REF6", DAY, "- Loan Drawdown", null, "-90"),
            cash("REF7", DAY, "Loan Drawdown", null, "90"));

    assertThat(result.entries()).hasSize(2);
    assertThat(result.toReport())
        .singleElement()
        .satisfies(s -> assertThat(s.row().reference()).isEqualTo("REF6"));
  }

  @Test
  void onlyAnEqualAmountOnTheSameDayIsARenewal() {
    var result =
        map(
            cash("REF6", DAY, "Loan Principal Repayment", null, "-400"),
            cash("REF7", "2027-01-16", "Loan Drawdown", null, "400"),
            cash("REF8", DAY, "Loan Drawdown", null, "401"));

    assertThat(result.renewals()).isEmpty();
    assertThat(result.entries()).hasSize(3).allMatch(e -> e instanceof Transfer);
  }

  @Test
  void oneRepaymentCancelsOnlyOneDrawdown() {
    var drawn = cash("REF7", DAY, "Loan Drawdown", null, "400");
    var result = map(cash("REF6", DAY, "Loan Principal Repayment", null, "-400"), drawn, drawn);

    assertThat(result.renewals()).hasSize(2);
    assertThat(result.entries()).hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"0.45", "-0.45"})
  void interestHasOneCategoryWhateverItsSign(String amount) {
    assertThat(map(cash("REF9", DAY, "Interest Paid or Received", null, amount)).entries())
        .containsExactly(
            new Categorised(
                "REF9",
                "Interest Paid or Received",
                LocalDate.parse(DAY),
                dec(amount),
                "Interest Paid"));
  }

  @ParameterizedTest
  @CsvSource({
    "Conversion, Example Income Fund, 10",
    "Securities Purchase, Example Income Fund, -10",
    "Dividends, Another Fund, 10",
    "Dividends, Example Income Fund, -10",
    "Loan Drawdown, , -10",
    "Loan Principal Repayment, , 10",
    "Transfer, , 0",
  })
  void whatIsNotUnderstoodIsReported(String type, String fund, String amount) {
    assertReported(cash("REF10", DAY, type, fund, amount));
  }

  @Test
  void rowsBeforeTheStartAreLeftOut() {
    var result =
        map(
            cash("REF11", "2026-12-31", "Dividends", "Example Income Fund", "1"),
            cash("REF12", "2027-01-01", "Dividends", "Example Income Fund", "2"));

    assertThat(result.entries()).singleElement().extracting("reference").isEqualTo("REF12");
    assertThat(result.toReport()).isEmpty();
  }

  private static void assertReported(WealthRow... rows) {
    var result = map(rows);
    assertThat(result.entries()).isEmpty();
    assertThat(result.toReport()).hasSize(rows.length);
  }

  private static WealthMapper.Result map(WealthRow... rows) {
    return WealthMapper.map(List.of(rows), FUNDS, "ocbc loan", FROM);
  }

  private static WealthRow sell(String reference, String date, String units, String price) {
    return new WealthRow(
        reference,
        LocalDate.parse(date),
        "SELL",
        "Example Income Fund",
        dec(units),
        dec(price),
        null);
  }

  private static WealthRow cash(
      String reference, String date, String type, String fund, String amount) {
    return new WealthRow(reference, LocalDate.parse(date), type, fund, null, null, dec(amount));
  }

  private static BigDecimal dec(String value) {
    return new BigDecimal(value);
  }
}
