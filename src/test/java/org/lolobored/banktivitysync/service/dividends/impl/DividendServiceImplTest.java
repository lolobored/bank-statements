package org.lolobored.banktivitysync.service.dividends.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dividends.DividendMatches;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry;
import org.lolobored.banktivitysync.service.rules.ImportPlan;

class DividendServiceImplTest {

  private static final String NUMBER = "0123456789";
  private static final String OTHER_NUMBER = "0987654321";
  private static final String TEXT = "GIRO 012345678OTHR 0123456789    GREAT EASTERN LIFE";
  private static final LocalDate PAID = LocalDate.of(2026, 12, 21);
  private static final LocalDate TODAY = LocalDate.of(2027, 1, 2);

  private final DividendService service = new DividendServiceImpl();
  private final ImportPlan plan = new ImportPlan();

  private static Account policy(String number) {
    Account policy = new Account();
    policy.setId(number);
    policy.setType("investment");
    policy.setBanktivityAccount("life insurance");
    return policy;
  }

  private static PolicyDividend dividend(
      String number, String symbol, String amount, LocalDate paid) {
    return new PolicyDividend(
        number, "life insurance", symbol, new BigDecimal(amount), "SGD", paid);
  }

  private static PolicyDividend dividend() {
    return dividend(NUMBER, "glsif", "50.25", PAID);
  }

  private static Transaction credit(String amount, LocalDate date, String label) {
    Transaction transaction = new Transaction();
    transaction.setType(Transaction.CREDIT_TYPE);
    transaction.setAmount(new BigDecimal(amount));
    transaction.setDate(date);
    transaction.setLabel(label);
    return transaction;
  }

  private static Transaction credit() {
    return credit("50.25", PAID.plusDays(10), TEXT);
  }

  private static Statement statement(String type, String currency, Transaction... transactions) {
    Statement statement = new Statement();
    statement.setAccountType(type);
    statement.setCurrency(currency);
    for (Transaction transaction : transactions) {
      statement.addTransaction(transaction);
    }
    return statement;
  }

  private static Statement bank(Transaction... transactions) {
    return statement(Statement.DEBIT_ACCOUNT, "SGD", transactions);
  }

  private DividendMatches match(List<PolicyDividend> dividends, Statement... statements) {
    return service.match(
        List.of(policy(NUMBER), policy(OTHER_NUMBER)), dividends, List.of(statements), TODAY);
  }

  private static void assertUnclear(
      DividendMatches matches, String reason, Transaction... credits) {
    assertThat(matches.matched()).isEmpty();
    assertThat(matches.unclear()).hasSize(credits.length);
    for (Transaction credit : credits) {
      assertThat(matches.unclear().get(credit)).isEqualTo(reason);
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 10, 21})
  void aCreditUpTo21DaysAfterThePaymentMatches(int days) {
    Transaction credit = credit("50.25", PAID.plusDays(days), TEXT);

    DividendMatches matches = match(List.of(dividend()), bank(credit));

    assertThat(matches.matched()).hasSize(1);
    assertThat(matches.matched().get(credit)).isEqualTo(dividend());
    assertThat(matches.unclear()).isEmpty();
    assertThat(matches.expected()).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {-1, 22})
  void aCreditOutsideThoseDaysDoesNotMatch(int days) {
    Transaction credit = credit("50.25", PAID.plusDays(days), TEXT);

    DividendMatches matches = match(List.of(dividend()), bank(credit));

    assertUnclear(matches, "no dividend of this amount", credit);
    assertThat(matches.expected()).containsExactly(dividend());
  }

  @ParameterizedTest
  @CsvSource({
    "50.26, SGD, 0123456789",
    "50.25, GBP, 0123456789",
    "50.25, SGD, 0987654321",
  })
  void anotherAmountCurrencyOrPolicyDoesNotMatch(String amount, String currency, String number) {
    Transaction credit = credit(amount, PAID, "GREAT EASTERN LIFE " + number);

    DividendMatches matches =
        match(List.of(dividend()), statement(Statement.DEBIT_ACCOUNT, currency, credit));

    assertUnclear(matches, "no dividend of this amount", credit);
    assertThat(matches.expected()).containsExactly(dividend());
  }

  @Test
  void theScaleOfTheAmountDoesNotMatter() {
    Transaction credit = credit("50.250", PAID, TEXT);

    DividendMatches matches = match(List.of(dividend()), bank(credit));

    assertThat(matches.matched().get(credit)).isEqualTo(dividend());
  }

  @Test
  void aTextOnSeveralLinesIsRead() {
    Transaction credit = credit("50.25", PAID, "GIRO\n0123456789\nGREAT EASTERN LIFE");

    DividendMatches matches = match(List.of(dividend()), bank(credit));

    assertThat(matches.matched().get(credit)).isEqualTo(dividend());
  }

  @Test
  void whatIsNotACreditOfAPolicyIsLeftAlone() {
    Transaction debit = credit("-50.25", PAID, TEXT);
    Transaction withoutNumber = credit("50.25", PAID, "GREAT EASTERN LIFE");
    Transaction withoutText = credit("50.25", PAID, null);
    Transaction digitBefore = credit("50.25", PAID, "GIRO 90123456789 GREAT EASTERN LIFE");
    Transaction digitAfter = credit("50.25", PAID, "GIRO 01234567890 GREAT EASTERN LIFE");
    Transaction entry = credit();
    entry.setInvestment(new InvestmentEntry.Dividend("1", PAID, entry.getAmount(), "glsif"));

    DividendMatches matches =
        match(
            List.of(dividend()),
            bank(debit, withoutNumber, withoutText, digitBefore, digitAfter, entry));

    assertThat(matches.matched()).isEmpty();
    assertThat(matches.unclear()).isEmpty();
    assertThat(matches.expected()).containsExactly(dividend());
  }

  @Test
  void aPolicyThatIsNotWantedIsLeftAlone() {
    DividendMatches matches =
        service.match(
            List.of(policy(OTHER_NUMBER)), List.of(dividend()), List.of(bank(credit())), TODAY);

    assertThat(matches.matched()).isEmpty();
    assertThat(matches.unclear()).isEmpty();
    assertThat(matches.expected()).isEmpty();
  }

  @Test
  void aCreditOfAnyStatementMatches() {
    Transaction credit = credit();

    DividendMatches matches =
        match(List.of(dividend()), statement(Statement.CREDIT_CARD, "SGD", credit), bank());

    assertThat(matches.matched().get(credit)).isEqualTo(dividend());
  }

  @Test
  void twoDividendsForOneCreditMatchNothing() {
    Transaction credit = credit();

    DividendMatches matches =
        match(List.of(dividend(), dividend(NUMBER, "glsgf", "50.25", PAID)), bank(credit));

    assertUnclear(matches, "several possible", credit);
    assertThat(matches.expected()).isEmpty();
  }

  @Test
  void twoCreditsForOneDividendMatchNothing() {
    Transaction first = credit("50.25", PAID.plusDays(9), TEXT);
    Transaction second = credit();

    DividendMatches matches = match(List.of(dividend()), bank(first), bank(second));

    assertUnclear(matches, "several possible", first, second);
    assertThat(matches.expected()).isEmpty();
  }

  @Test
  void aCreditWithoutADividendIsUnclear() {
    Transaction credit = credit();

    assertUnclear(match(List.of(), bank(credit)), "no dividend of this amount", credit);
  }

  @Test
  void equalTransactionsAreKeptApart() {
    Transaction first = credit();
    Transaction second = credit();
    assertThat(first).isEqualTo(second);

    DividendMatches matches = match(List.of(dividend()), bank(first, second));

    assertUnclear(matches, "several possible", first, second);
    assertThat(matches.unclear().get(credit())).isNull();
  }

  @Test
  void aTextWithTwoPoliciesIsUnclear() {
    Transaction credit = credit("50.25", PAID, NUMBER + " " + OTHER_NUMBER);
    PolicyDividend other = dividend(OTHER_NUMBER, "glsgf", "70.00", PAID);

    DividendMatches matches = match(List.of(dividend(), other), bank(credit));

    assertUnclear(matches, "several possible", credit);
    assertThat(matches.expected()).containsExactly(other);
  }

  @Test
  void aDividendIsExpectedWhileItsCreditMayStillCome() {
    PolicyDividend oldest = dividend(NUMBER, "glsif", "10.00", TODAY.minusDays(21));
    PolicyDividend tooOld = dividend(NUMBER, "glsif", "20.00", TODAY.minusDays(22));
    PolicyDividend nextWeek = dividend(NUMBER, "glsif", "30.00", TODAY.plusDays(7));
    PolicyDividend credited = dividend();

    DividendMatches matches = match(List.of(oldest, tooOld, nextWeek, credited), bank(credit()));

    assertThat(matches.expected()).containsExactly(oldest, nextWeek);
  }

  @Test
  void nothingIsExpectedWithoutABankStatement() {
    DividendMatches matches = match(List.of(dividend()), statement(Statement.CREDIT_CARD, "SGD"));

    assertThat(matches.expected()).isEmpty();
  }

  @Test
  void aReceivedDividendIsPlannedWhereItsCashIs() {
    InvestmentEntry.Dividend dividend =
        new InvestmentEntry.Dividend("REF1", PAID, new BigDecimal("7.00"), "exmpl");
    Transaction tx = credit("7.00", PAID, "REF1 Dividends");

    service.planReceived(plan, "ocbc funds", tx, dividend);

    assertThat(plan.getReady())
        .containsExactly(
            new ImportPlan.Ready(
                "ocbc funds",
                tx,
                new NewTransaction(
                    PAID,
                    "Dividend exmpl",
                    null,
                    List.of(
                        new NewTransaction.Line(
                            "ocbc funds",
                            new BigDecimal("7.00"),
                            "REF1 Dividends",
                            new NewTransaction.Security("exmpl", null, null, null)))),
                "Investment Income"));
  }
}
