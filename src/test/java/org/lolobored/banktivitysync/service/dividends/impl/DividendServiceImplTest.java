package org.lolobored.banktivitysync.service.dividends.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.dedup.DedupReport;
import org.lolobored.banktivitysync.service.dividends.DividendMatches;
import org.lolobored.banktivitysync.service.dividends.DividendService;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.InvestmentEntry;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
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

    assertUnclear(matches, "no matching dividend was read", credit);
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

    assertUnclear(matches, "no matching dividend was read", credit);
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

    assertUnclear(match(List.of(), bank(credit)), "no matching dividend was read", credit);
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

  /** It may be the credit of either, so the ordinary one isn't certain any more. */
  @Test
  void aCreditOfTwoPoliciesMakesAnotherOneUnclear() {
    Transaction ordinary = credit();
    Transaction ofBoth = credit("50.25", PAID.plusDays(9), NUMBER + " " + OTHER_NUMBER);

    DividendMatches matches = match(List.of(dividend()), bank(ordinary, ofBoth));

    assertUnclear(matches, "several possible", ordinary, ofBoth);
    assertThat(matches.expected()).isEmpty();
  }

  @Test
  void aMatchedCreditIsPlanned() {
    Transaction credit = credit();
    DividendMatches matches = match(List.of(dividend()), bank(credit));

    assertThat(service.plan(plan, "ocbc savings", credit, matches)).isTrue();

    var fund = new NewTransaction.Security("glsif", null, null, null, new BigDecimal("50.25"));
    assertThat(plan.getReady())
        .containsExactly(
            new ImportPlan.Ready(
                "ocbc savings",
                credit,
                new NewTransaction(
                    credit.getDate(),
                    "Dividend glsif",
                    null,
                    List.of(
                        new NewTransaction.Line("ocbc savings", new BigDecimal("50.25"), TEXT),
                        new NewTransaction.Line("life insurance", BigDecimal.ZERO, null, fund))),
                "Investment Income"));
    assertThat(plan.getNotes()).isEmpty();
    assertThat(plan.getHeldAccounts()).isEmpty();
  }

  @Test
  void anUnclearCreditIsHeldWithANoteAndAWarning(CapturedOutput output) {
    Transaction credit = credit();
    DividendMatches matches = match(List.of(), bank(credit));

    assertThat(service.plan(plan, "ocbc savings", credit, matches)).isTrue();

    String note = "2026-12-31 50.25, credit of a policy: no matching dividend was read";
    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes())
        .isEqualTo(Map.of("Not created, to check by hand: ocbc savings", List.of(note)));
    assertThat(plan.getHeldAccounts()).containsExactly("ocbc savings");
    assertThat(output).contains("WARN").contains("Not created in [ocbc savings]: " + note);
  }

  @Test
  void anotherCreditIsNotPlanned() {
    Transaction salary = credit("50.25", PAID, "SALARY");
    // equal to the matched one, but not the one that was matched
    Transaction equal = credit();
    DividendMatches matches = match(List.of(dividend()), bank(credit(), salary));

    assertThat(service.plan(plan, "ocbc savings", salary, matches)).isFalse();
    assertThat(service.plan(plan, "ocbc savings", equal, matches)).isFalse();

    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEmpty();
    assertThat(plan.getHeldAccounts()).isEmpty();
  }

  @Test
  void dividendsWithoutACreditAreNoted(CapturedOutput output) {
    plan.account("ocbc savings", "SGD");

    service.noteExpected(plan, match(List.of(dividend()), bank()));

    String note = "2026-12-21 50.25 SGD of [glsif] in [life insurance]";
    assertThat(plan.getNotes()).isEqualTo(Map.of("Dividends expected", List.of(note)));
    assertThat(output).contains("Dividend expected: " + note);
  }

  @Test
  void noDividendIsExpectedWhenAnAccountWasNotDownloaded() {
    plan.account("uob current", "SGD");
    plan.notDownloaded("ocbc savings");

    service.noteExpected(plan, match(List.of(dividend()), bank()));

    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void nothingWrittenHereShowsAPolicysNumber(CapturedOutput output) {
    Transaction matched = credit();
    Transaction unclear = credit("12.34", PAID, TEXT);
    PolicyDividend expected = dividend(OTHER_NUMBER, "glsgf", "70.00", PAID);
    DividendMatches matches = match(List.of(dividend(), expected), bank(matched, unclear));
    service.plan(plan, "ocbc savings", matched, matches);
    service.plan(plan, "ocbc savings", unclear, matches);
    service.noteExpected(plan, matches);

    assertThat(plan.getReady()).hasSize(1);
    assertThat(plan.getNotes()).hasSize(2);
    assertThat(plan.getReady().get(0).toCreate().title()).isEqualTo("Dividend glsif");
    assertThat(matches).hasToString("DividendMatches[matched=1, unclear=1, byHand=0, expected=1]");
    for (String text : List.of(plan.getNotes().toString(), output.getAll(), matches.toString())) {
      assertThat(text).doesNotContain(NUMBER, OTHER_NUMBER);
    }
  }

  private static final LocalDate SUSPECT = LocalDate.of(2026, 12, 29);

  private static final String HELD = "Not created, to check by hand: ocbc savings";

  private final DedupReport report = new DedupReport();
  private final DedupReport.AccountSection section =
      report.section("360 Account", DedupReport.Mode.BANKTIVITY, "ocbc savings");

  /** A line of the bank account whose transaction has these other lines. */
  private static BanktivityLine line(
      LocalDate date, String title, String rawDetails, String... otherAccounts) {
    return new BanktivityLine(
        date, new BigDecimal("50.25"), title, List.of(otherAccounts), rawDetails);
  }

  private static BanktivityLine byHand(LocalDate date) {
    return line(date, "Dividend glsif", null, "life insurance", "Investment Income");
  }

  /** Matches, compares with these lines of Banktivity, and plans every credit. */
  private void planned(
      List<PolicyDividend> dividends, List<Transaction> credits, BanktivityLine... lines) {
    planned(savings(null), dividends, credits, lines);
  }

  private void planned(
      Account account,
      List<PolicyDividend> dividends,
      List<Transaction> credits,
      BanktivityLine... lines) {
    Statement statement = bank(credits.toArray(Transaction[]::new));
    statement.setAccountNumber("360 Account");
    Account other = policy(OTHER_NUMBER);
    other.setBanktivityAccount("other insurance");
    List<Account> policies = List.of(policy(NUMBER), other);
    DividendMatches matches =
        service.compare(
            service.match(policies, dividends, List.of(statement), TODAY),
            policies,
            List.of(statement),
            Map.of("360 Account", account),
            Map.of("ocbc savings", List.of(lines)),
            report);
    credits.forEach(c -> assertThat(service.plan(plan, "ocbc savings", c, matches)).isTrue());
  }

  private void assertSettled() {
    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEmpty();
    assertThat(plan.getHeldAccounts()).isEmpty();
  }

  private void assertHeld(String... notes) {
    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEqualTo(Map.of(HELD, List.of(notes)));
    assertThat(plan.getHeldAccounts()).containsExactly("ocbc savings");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "Dividend glsif"})
  void aDividendEnteredByHandIsDone(String title, CapturedOutput output) {
    Transaction credit = credit();
    section.created(credit, SUSPECT, "same amount in Banktivity on 2027-01-02: \"" + title + "\"");

    planned(
        List.of(dividend()),
        List.of(credit),
        line(credit.getDate().plusDays(2), title, null, "life insurance", "Investment Income"));

    assertSettled();
    assertThat(output)
        .contains("INFO")
        .contains("Already in Banktivity [ocbc savings], entered by hand: 2026-12-31 50.25")
        .doesNotContain("WARN", NUMBER);
  }

  @ParameterizedTest
  @ValueSource(strings = {"life insurance", "other insurance"})
  void anUnclearCreditEnteredByHandInAnyPolicysAccountIsDone(String policyAccount) {
    planned(List.of(), List.of(credit()), line(PAID.plusDays(10), "GE", " ", policyAccount));

    assertSettled();
  }

  @Test
  void aDividendHasToBeInItsOwnPolicysAccount() {
    Transaction credit = credit();
    section.created(credit, SUSPECT, "same amount in Banktivity on 2026-12-31: \"GE\"");

    planned(
        List.of(dividend()),
        List.of(credit),
        line(credit.getDate(), "GE", null, "other insurance"));

    assertHeld(
        "2026-12-31 50.25, credit of a policy: maybe already in Banktivity:"
            + " same amount on 2026-12-29");
  }

  @Test
  void anEntryWithoutThePolicysAccountLeavesADoubt(CapturedOutput output) {
    Transaction credit = credit();
    section.created(credit, SUSPECT, "same amount in Banktivity on 2026-12-31: \"Dividend glsif\"");

    planned(
        List.of(dividend()),
        List.of(credit),
        line(credit.getDate(), "Dividend glsif", null, "Investment Income"));

    String note =
        "2026-12-31 50.25, credit of a policy: maybe already in Banktivity:"
            + " same amount on 2026-12-29";
    assertHeld(note);
    assertThat(output).contains("WARN").contains("Not created in [ocbc savings]: " + note);
  }

  @ParameterizedTest
  @ValueSource(strings = {NUMBER, "01234-56789", "0123 456 789", OTHER_NUMBER})
  void aDoubtDoesNotShowAPolicysNumber(String number, CapturedOutput output) {
    Transaction credit = credit();
    section.created(
        credit, SUSPECT, "same amount in Banktivity on 2026-12-31: \"GE " + number + "\"");

    planned(List.of(dividend()), List.of(credit));

    assertHeld(
        "2026-12-31 50.25, credit of a policy: maybe already in Banktivity:"
            + " same amount on 2026-12-29");
    assertThat(output).doesNotContain(number);
  }

  /** As it is for any transaction: the line is another credit's. */
  @Test
  void anEntryOfAnotherDownloadLeavesNoDoubt() {
    Transaction credit = credit();
    section.created(credit, SUSPECT, "same amount" + DedupReport.MATCHED_ELSEWHERE);

    planned(List.of(dividend()), List.of(credit));

    assertThat(plan.getReady()).hasSize(1);
    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void aLineWithTheBanksTextWasNotEnteredByHand() {
    planned(
        List.of(), List.of(credit()), line(PAID.plusDays(10), "GE", "GIRO 77", "life insurance"));

    assertHeld("2026-12-31 50.25, credit of a policy: no matching dividend was read");
  }

  @Test
  void anotherAmountIsNotTheCredit() {
    planned(List.of(), List.of(credit("50.26", PAID, TEXT)), byHand(PAID));

    assertHeld("2026-12-21 50.26, credit of a policy: no matching dividend was read");
  }

  @Test
  void oneLineIsTheEntryOfOneCredit() {
    Transaction first = credit();
    Transaction second = credit();

    planned(List.of(dividend()), List.of(first, second), byHand(first.getDate()));

    assertHeld("2026-12-31 50.25, credit of a policy: several possible");
  }

  @Test
  void theNearestCreditIsTheOneEnteredByHand() {
    Transaction first = credit("50.25", PAID.plusDays(7), TEXT);
    Transaction second = credit("50.25", PAID.plusDays(10), TEXT);

    planned(List.of(), List.of(first, second), byHand(second.getDate()));

    assertHeld("2026-12-28 50.25, credit of a policy: no matching dividend was read");
  }

  @Test
  void twoEqualLinesAreTheEntriesOfTwoCredits() {
    planned(
        List.of(dividend()),
        List.of(credit(), credit()),
        byHand(PAID.plusDays(10)),
        byHand(PAID.plusDays(10)));

    assertSettled();
  }

  @Test
  void aLineThatDuplicateDetectionUsedIsNotAnotherCreditsEntry() {
    Transaction dropped = credit();
    section.matched(dropped, PAID.plusDays(10), "Dividend glsif");

    planned(List.of(), List.of(credit()), byHand(PAID.plusDays(10)));

    assertHeld("2026-12-31 50.25, credit of a policy: no matching dividend was read");
  }

  /** Without a dividend, it may have been entered on any payment date the credit can have. */
  @ParameterizedTest
  @CsvSource({
    ", 5, true",
    ", 6, false",
    ", -26, true",
    ", -27, false",
    "1, 1, true",
    "1, 2, false",
    "1, -22, true",
    "1, -23, false"
  })
  void anUnclearCreditsEntryByHandIsAtMostThatFarAway(Integer tolerance, int days, boolean done) {
    planned(savings(tolerance), List.of(), List.of(credit()), byHand(PAID.plusDays(10 + days)));

    if (done) assertSettled();
    else assertHeld("2026-12-31 50.25, credit of a policy: no matching dividend was read");
  }

  /** The credit is 10 days after the payment. */
  @ParameterizedTest
  @CsvSource({
    ", 0, true",
    ", -5, true",
    ", -6, false",
    ", 15, true",
    ", 16, false",
    "1, -1, true",
    "1, -2, false",
    "1, 11, true",
    "1, 12, false"
  })
  void aDividendsEntryByHandIsFromItsPaymentToItsCredit(
      Integer tolerance, int daysAfterPayment, boolean done) {
    planned(
        savings(tolerance),
        List.of(dividend()),
        List.of(credit()),
        byHand(PAID.plusDays(daysAfterPayment)));

    if (done) assertSettled();
    else assertThat(plan.getReady()).hasSize(1);
  }

  @Test
  void onThePaymentDateADividendHasToBeInItsOwnPolicysAccountToo() {
    planned(List.of(dividend()), List.of(credit()), line(PAID, "GE", null, "other insurance"));

    assertThat(plan.getReady()).hasSize(1);
  }

  private static Account savings(Integer tolerance) {
    Account account = new Account();
    account.setBanktivityAccount("ocbc savings");
    account.setDateTolerance(tolerance);
    return account;
  }

  @ParameterizedTest
  @CsvSource({
    "0123456789, GIRO 01234-56789 GE",
    "0123456789, GIRO 0123 456 789 GE",
    "01234-56789, GIRO 0123456789 GE",
    "0123 456 789, GIRO 01234 - 56789 GE"
  })
  void aNumberIsRecognisedWhateverItsSpacesAndHyphens(String number, String text) {
    Transaction credit = credit("50.25", PAID, text);
    PolicyDividend dividend = dividend(number, "glsif", "50.25", PAID);

    DividendMatches matches =
        service.match(List.of(policy(number)), List.of(dividend), List.of(bank(credit)), TODAY);

    assertThat(matches.matched().get(credit)).isEqualTo(dividend);
  }

  @ParameterizedTest
  @ValueSource(strings = {"GIRO 90123-456789 GE", "GIRO 0123-4567890 GE", "GIRO 0123/456789 GE"})
  void aLongerNumberIsNotThePolicys(String text) {
    DividendMatches matches =
        service.match(
            List.of(policy("01234-56789")),
            List.of(),
            List.of(bank(credit("50.25", PAID, text))),
            TODAY);

    assertThat(matches.unclear()).isEmpty();
  }
}
