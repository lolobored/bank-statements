package org.lolobored.banktivitysync.service.investment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.service.dividends.impl.DividendServiceImpl;
import org.lolobored.banktivitysync.service.investment.ocbc.WealthMapper;
import org.lolobored.banktivitysync.service.investment.ocbc.WealthRow;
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
}
