package org.lolobored.banktivitysync.service.investment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.service.dividends.impl.DividendServiceImpl;
import org.lolobored.banktivitysync.service.investment.ocbc.WealthMapper;
import org.lolobored.banktivitysync.service.investment.ocbc.WealthRow;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.lolobored.banktivitysync.service.rules.TransferPairer;

/** Every reference, fund and figure here is invented. */
class InvestmentPlannerTest {

  private static final String FUNDS = "ocbc funds";
  private static final String SAVINGS = "ocbc savings";
  private static final LocalDate DAY = LocalDate.parse("2027-01-15");
  private static final Map<String, String> SYMBOLS = Map.of("Example Income Fund", "EXMPL");

  private final ImportPlan plan = new ImportPlan();
  private final InvestmentPlanner planner = new InvestmentPlanner(new DividendServiceImpl());

  @Test
  void sale() {
    planned(
        new WealthRow("REF2", DAY, "SELL", "Example Income Fund", dec("100"), dec("10.0000"), null),
        cash("REF2", "Securities Sale", null, "995.00"));

    assertThat(plan.getReady())
        .singleElement()
        .extracting(ImportPlan.Ready::toCreate)
        .isEqualTo(
            new NewTransaction(
                DAY,
                "Sell EXMPL",
                null,
                List.of(
                    new NewTransaction.Line(
                        FUNDS,
                        dec("995.00"),
                        "REF2 SELL",
                        new NewTransaction.Security(
                            "EXMPL", dec("100"), dec("10.0000"), dec("5.00"))))));
    assertThat(plan.toMarkdown()).contains("| Sell EXMPL | 100 | 10.0000 | 5.00 |");
  }

  @Test
  void aDividendStaysInTheInvestmentAccount() {
    planned(cash("REF1", "Dividends", "Example Income Fund", "7"));

    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.account()).isEqualTo(FUNDS);
          assertThat(r.category()).isEqualTo("Investment Income");
          assertThat(r.transaction().getLabel()).isEqualTo("REF1 Dividends");
          assertThat(r.toCreate())
              .isEqualTo(
                  new NewTransaction(
                      DAY,
                      "Dividend EXMPL",
                      null,
                      List.of(
                          new NewTransaction.Line(
                              FUNDS,
                              dec("7"),
                              "REF1 Dividends",
                              new NewTransaction.Security("EXMPL", null, null, null)))));
        });
  }

  @Test
  void aLoanRepaymentHasALineInTheLoanThatTheBankDidNotGive() {
    planned(cash("REF5", "Loan Principal Repayment", null, "-400"));

    assertThat(plan.getReady().get(0).toCreate().lines())
        .containsExactly(
            new NewTransaction.Line(FUNDS, dec("-400"), "REF5 Loan Principal Repayment"),
            new NewTransaction.Line("ocbc loan", dec("400"), null));
  }

  @Test
  void onlyATransferIsPairedWithTheCashAccount() {
    plan.account(SAVINGS, "SGD");
    for (String amount : List.of("-50", "-7")) {
      Transaction tx = new Transaction();
      tx.setDate(DAY);
      tx.setAmount(dec(amount));
      tx.setLabel("TO WEALTH");
      plan.add(SAVINGS, tx, new ImportSuggestion("wealth", null, FUNDS, true, "rule", List.of()));
    }
    planned(
        cash("REF4", "Transfer", null, "50"),
        // the opposite of the second transfer, but it isn't one
        cash("REF1", "Dividends", "Example Income Fund", "7"));

    TransferPairer.pair(plan, Map.of(), java.util.Set.of(FUNDS, SAVINGS));

    assertThat(plan.getTransfers())
        .singleElement()
        .satisfies(t -> {
          assertThat(t.fromAccount()).isEqualTo(SAVINGS);
          assertThat(t.toAccount()).isEqualTo(FUNDS);
          assertThat(t.to().getLabel()).isEqualTo("REF4 Transfer");
        });
    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> assertThat(r.category()).isEqualTo("Investment Income"));
  }

  @Test
  void holdingsThatAgreeGiveNoDifference() {
    assertThat(
            HoldingsComparison.differences(
                holdings("12.30", Map.of("EXAMPLE income fund", dec("100.50"))),
                new InvestmentPosition(
                    dec("12.3"), Map.of("EXMPL", dec("100.49999999999999"), "OLD", dec("0"))),
                SYMBOLS))
        .isEmpty();
  }

  @Test
  void everyDifferenceIsReported() {
    assertThat(
            HoldingsComparison.differences(
                holdings("12.30", Map.of("Example Income Fund", dec("100"), "New Fund", dec("3"))),
                new InvestmentPosition(dec("10"), Map.of("EXMPL", dec("90"), "GONE", dec("4"))),
                SYMBOLS))
        .containsExactlyInAnyOrder(
            "Cash: bank 12.30, Banktivity 10, difference 2.30",
            "Fund not in the config: New Fund, 3",
            "Units of EXMPL: bank 100, Banktivity 90, difference 10",
            "Units of GONE: bank 0, Banktivity 4, difference -4");
  }

  private void planned(WealthRow... rows) {
    var result =
        WealthMapper.map(List.of(rows), SYMBOLS, "ocbc loan", LocalDate.parse("2027-01-01"));
    var download = new InvestmentDownload(result.entries(), List.of(), BigDecimal.ZERO, Map.of());
    plan.account(FUNDS, "SGD");
    InvestmentPlanner.toStatement("wealth-1", "SGD", download)
        .getTransactions()
        .forEach(tx -> planner.add(plan, FUNDS, tx, SAVINGS));
  }

  private static InvestmentDownload holdings(String cash, Map<String, BigDecimal> units) {
    return new InvestmentDownload(List.of(), List.of(), dec(cash), units);
  }

  private static WealthRow cash(String reference, String type, String fund, String amount) {
    return new WealthRow(reference, DAY, type, fund, null, null, dec(amount));
  }

  private static BigDecimal dec(String value) {
    return new BigDecimal(value);
  }

  private static final String POLICY = "Example Policy";
  private static final String TO_CHECK = "Not created, to check by hand: " + POLICY;

  private static PolicyTrade trade(
      Kind kind, LocalDate date, String units, String price, String amount) {
    String type = kind == Kind.FEE ? "Policy Fee" : "Net Investment Premium";
    return new PolicyTrade(
        POLICY, kind, type, "EXIN", date, dec(units), dec(price), dec(amount), 5);
  }

  private static PolicyTrade purchase() {
    return trade(Kind.PURCHASE, DAY, "1600.00", "1.250", "2000.00");
  }

  private static PolicyTrade fee() {
    return trade(Kind.FEE, DAY, "40.00", "1.250", "50.00");
  }

  private static PolicyTrade dividend(String units, String amount) {
    return new PolicyTrade(
        POLICY,
        Kind.REINVESTED_DIVIDEND,
        "Regular AMC",
        "EXIN",
        DAY,
        dec(units),
        dec("1.2"),
        dec(amount),
        5);
  }

  private static BanktivityTrade existing(int daysAway, String units, String amount) {
    return new BanktivityTrade(DAY.plusDays(daysAway), "exin", dec(units), dec(amount));
  }

  private void compared(List<PolicyTrade> trades, BanktivityTrade... existing) {
    planner.addTrades(plan, trades, Map.of(POLICY, List.of(existing)));
  }

  private List<String> created() {
    return plan.getReady().stream().map(r -> r.toCreate().title()).toList();
  }

  @Test
  void aPurchaseIsPaidWithTheAccountsCash() {
    compared(List.of(purchase()));

    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.account()).isEqualTo(POLICY);
          assertThat(r.category()).isNull();
          assertThat(r.toCreate())
              .isEqualTo(
                  new NewTransaction(
                      DAY,
                      "Buy EXIN",
                      null,
                      List.of(
                          new NewTransaction.Line(
                              POLICY,
                              dec("-2000.00"),
                              "Net Investment Premium",
                              new NewTransaction.Security(
                                  "EXIN", dec("1600.00"), dec("1.250"), BigDecimal.ZERO)))));
        });
  }

  @Test
  void aFeeIsASalePaidOutToItsCategory() {
    compared(List.of(fee()));

    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.category()).isEqualTo("Fees");
          // chooses the expense when a category of income has the same name
          assertThat(r.transaction().getAmount()).isEqualTo("-50.00");
          assertThat(r.toCreate())
              .isEqualTo(
                  new NewTransaction(
                      DAY,
                      "Policy fee EXIN",
                      null,
                      List.of(
                          new NewTransaction.Line(
                              POLICY,
                              dec("-50.00"),
                              "Policy Fee",
                              NewTransaction.Security.paidOut(
                                  "EXIN", dec("40.00"), dec("1.250"))))));
        });
    assertThat(plan.toMarkdown())
        .contains("| -50.00 | Example Policy | Policy fee EXIN | 40.00 | 1.250 | 0 | Fees |");
  }

  @Test
  void whatBanktivityHasIsNotCreated() {
    compared(
        List.of(purchase(), fee()),
        existing(5, "1600.0000001", "-2000"),
        existing(-5, "-39.9999999", "50"));

    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void anEntryTooFarAwayIsAnotherOne() {
    compared(List.of(purchase()), existing(6, "1600", "-2000"));

    assertThat(created()).containsExactly("Buy EXIN");
  }

  @Test
  void anEntryWithOneOtherFigureIsToCheck() {
    compared(List.of(purchase()), existing(1, "1600", "-2001"));
    compared(List.of(purchase()), existing(1, "1599", "-2000"));

    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).containsOnlyKeys(TO_CHECK);
    assertThat(plan.getNotes().get(TO_CHECK))
        .hasSize(2)
        .allSatisfy(
            note -> assertThat(note).contains("Net Investment Premium", "2000.00", "2027-01-16"));
  }

  @Test
  void theNoteShowsUnitsWithoutTheErrorOfTheirStorage() {
    compared(List.of(fee()), existing(0, "-39.999999999999998", "50.01"));

    assertThat(plan.getNotes().get(TO_CHECK))
        .singleElement()
        .asString()
        .endsWith("Banktivity has 40 units for 50.01 on " + DAY);
  }

  @Test
  void aBonusOfTheSameDayDoesNotHideThePremium() {
    compared(List.of(purchase()), existing(0, "480", "-600"));

    assertThat(created()).containsExactly("Buy EXIN");
    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void anEntrySettlesOneRowOnly() {
    compared(List.of(purchase(), purchase()), existing(0, "1600", "-2000"));

    assertThat(created()).containsExactly("Buy EXIN");
    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void aPurchaseDoesNotSettleAFee() {
    compared(List.of(fee()), existing(0, "40", "-50"));

    assertThat(created()).containsExactly("Policy fee EXIN");
  }

  @Test
  void anotherFundDoesNotSettleAFee() {
    compared(List.of(fee()), new BanktivityTrade(DAY, "EXGR", dec("-40"), dec("50")));

    assertThat(created()).containsExactly("Policy fee EXIN");
  }

  @Test
  void anExactEntryCountsBeforeANearerAlmostEqualOne() {
    compared(List.of(purchase()), existing(0, "1600", "-2001"), existing(3, "1600", "-2000"));

    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEmpty();
  }

  @Test
  void theNearestEqualEntriesAreMatchedFirst() {
    PolicyTrade later = trade(Kind.FEE, DAY.plusDays(4), "40.00", "1.250", "50.00");

    // the first row could take either
    compared(List.of(fee(), later), existing(4, "-40", "50"), existing(-5, "-40", "50"));

    assertThat(plan.getReady()).isEmpty();
  }

  @Test
  void entriesAreCreatedInTheOrderOfTheirDates() {
    compared(List.of(purchase(), trade(Kind.FEE, DAY.minusDays(2), "40", "1.25", "50")));

    assertThat(created()).containsExactly("Policy fee EXIN", "Buy EXIN");
  }

  @Test
  void aReinvestedDividendIsAnIncomeThatBoughtUnits() {
    compared(List.of(dividend("25.000", "30.00")));

    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.category()).isEqualTo("Investment Income");
          // chooses the income when a category of expenses has the same name
          assertThat(r.transaction().getAmount()).isEqualTo("30.00");
          assertThat(r.toCreate())
              .isEqualTo(
                  new NewTransaction(
                      DAY,
                      "Dividend EXIN",
                      null,
                      List.of(
                          new NewTransaction.Line(
                              POLICY,
                              dec("30.00"),
                              "Regular AMC",
                              NewTransaction.Security.reinvested(
                                  "EXIN", dec("25.000"), dec("1.2"))))));
        });
    assertThat(plan.toMarkdown())
        .contains(
            "| 30.00 | Example Policy | Dividend EXIN | 25.000 | 1.2 | 0 | Investment Income |");
  }

  /** Banktivity gives its units as added, and its amount as spent. */
  @Test
  void aReinvestedDividendThatBanktivityHasIsNotCreated() {
    compared(List.of(dividend("25.000", "30.00")), existing(5, "25", "-30"));
    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getNotes()).isEmpty();

    compared(List.of(dividend("25.000", "30.00")), existing(6, "25", "-30"));
    assertThat(created()).containsExactly("Dividend EXIN");
  }

  @Test
  void oneOfTwoDividendsOfTheSameDayIsMissing() {
    compared(
        List.of(dividend("25.000", "30.00"), dividend("12.500", "15.00")),
        existing(0, "25", "-30"));

    assertThat(plan.getReady())
        .singleElement()
        .satisfies(r -> assertThat(r.transaction().getAmount()).isEqualTo("15.00"));
  }

  @Test
  void aReinvestedDividendWithAnotherAmountIsToCheck() {
    compared(List.of(dividend("25.000", "30.00")), existing(0, "25", "-30.01"));

    assertThat(plan.getReady()).isEmpty();
    assertThat(plan.getHeldTrades()).isEqualTo(1);
    assertThat(plan.getNotes().get(TO_CHECK))
        .singleElement()
        .asString()
        .contains("25 units for 30.01");
  }
}
