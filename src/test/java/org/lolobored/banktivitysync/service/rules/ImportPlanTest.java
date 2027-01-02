package org.lolobored.banktivitysync.service.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.service.prices.PriceChange;

class ImportPlanTest {

  private static Transaction tx(String label, String amount) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2026, 12, 28));
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel(label);
    return tx;
  }

  @Test
  void listsEachTransactionWithItsChoiceAndCountsReviews() {
    ImportPlan plan = new ImportPlan();
    plan.add(
        "ocbc-card",
        tx("-1234 7-ELEVEN|HARBOURF", "-19.40"),
        new ImportSuggestion("7 eleven", "Groceries", null, false, "rule → template 4", List.of()));
    plan.add(
        "ocbc-card",
        tx("BILL PAYMENT INB 5413", "500.00"),
        new ImportSuggestion(
            "credit card payment",
            null,
            "ocbc-savings",
            true,
            "rule → template 3",
            List.of("transfer")));
    plan.add(
        "ocbc-card",
        tx("SOME NEW SHOP", "-5.00"),
        new ImportSuggestion(
            "SOME NEW SHOP", null, null, false, "no rule", List.of("no rule matches")));
    plan.account("uob-checking", "SGD");

    String md = plan.toMarkdown();

    assertThat(md).contains("**Nothing was written.**");
    assertThat(md).contains("| ocbc-card | 3 | 1 | 2 |");
    assertThat(md).contains("| uob-checking | 0 | 0 | 0 |");
    assertThat(md)
        .contains(
            "| 2026-12-28 | -19.40 | -1234 7-ELEVEN\\|HARBOURF | 7 eleven | Groceries |  | rule →"
                + " template 4 |");
    assertThat(md).contains("→ transfer to ocbc-savings | ⚠ transfer |");
    assertThat(md).contains("*(none: Unknown)* | ⚠ no rule matches |");
    assertThat(md).doesNotContain("## uob-checking");
  }

  @Test
  void accountThatCouldNotBePlannedSaysWhy() {
    ImportPlan plan = new ImportPlan();
    plan.account("ocbc-card", "SGD");
    plan.error("ocbc-card", "banktivity-cli failed");

    assertThat(plan.toMarkdown()).contains("**ocbc-card: no plan.** banktivity-cli failed");
  }

  @Test
  void listsPairedTransfersOnceAndLateSidesSeparately() {
    ImportPlan plan = new ImportPlan();
    plan.account("ocbc-savings", "SGD");
    plan.addTransfer(
        new ImportPlan.Transfer(
            "ocbc-savings",
            tx("OTHR-Other 123", "-500.00"),
            "uob-checking",
            tx("Inward Credit-FAST", "500.00"),
            "transfer"));
    plan.addAlreadyThere(
        new ImportPlan.AlreadyThere(
            "uob-checking",
            tx("Inward late", "250.00"),
            "ocbc-savings",
            LocalDate.of(2026, 12, 26)));

    String md = plan.toMarkdown();

    assertThat(md).contains("| *Transfers (both sides)* | 1 | 1 | 0 |");
    assertThat(md)
        .contains(
            "| 2026-12-28 | 500.00 | ocbc-savings | uob-checking | transfer | OTHR-Other 123 |"
                + " Inward Credit-FAST |");
    assertThat(md)
        .contains(
            "| 2026-12-28 | 250.00 | uob-checking | Inward late | ocbc-savings | 2026-12-26 |");
  }

  @Test
  void listsMatchedSchedulesAsStillDue() {
    ImportPlan plan = new ImportPlan();
    plan.addScheduled(
        new ImportPlan.Scheduled(
            "uob-checking", tx("bank text", "80.00"), "jane doe", List.of(10L, 11L)));

    assertThat(plan.toMarkdown())
        .contains("| 2026-12-28 | 80.00 | uob-checking | bank text | jane doe | 10 or 11 |");
  }

  @Test
  void listsThePricesWithTheOnesBanktivityHas() {
    ImportPlan plan = new ImportPlan();
    LocalDate day = LocalDate.of(2027, 1, 1);
    plan.prices(
        List.of(
            new PriceChange("exmpl", day, new BigDecimal("1.50"), new BigDecimal("1.52"), false),
            // as Banktivity stores 61.63
            new PriceChange(
                "glex", day, new BigDecimal("61.629999999999995"), new BigDecimal("61.63"), true),
            new PriceChange("newf", day, null, new BigDecimal("2.10"), false),
            new PriceChange("unrd", day, null, new BigDecimal("3.10"), false, "no access")));

    String md = plan.toMarkdown();

    assertThat(md).contains("## Prices", "| Security | Date | In Banktivity | New price |");
    assertThat(md).contains("| exmpl | 2027-01-01 | 1.50 | 1.52 |");
    assertThat(md).contains("| glex | 2027-01-01 | 61.63 | unchanged |");
    assertThat(md).contains("| newf | 2027-01-01 | - | 2.10 |");
    assertThat(md).contains("| unrd | 2027-01-01 | ? | 3.10 |");
    // no transactions were wanted, or there are none
    assertThat(md).doesNotContain("Would create");
  }

  @Test
  void hasNoPricesSectionWithoutPrices() {
    ImportPlan plan = new ImportPlan();
    plan.account("uob current", "SGD");
    plan.prices(List.of());

    assertThat(plan.toMarkdown()).doesNotContain("## Prices").contains("Would create");
  }

  @Test
  void listsADividendWithTheAccountsOfItsCashAndItsFund() {
    ImportPlan plan = new ImportPlan();
    Transaction credit = tx("GREAT EASTERN LIFE", "50.25");
    var fund = new NewTransaction.Security("glsif", null, null, null, new BigDecimal("50.25"));
    plan.addReady(
        new ImportPlan.Ready(
            "ocbc savings",
            credit,
            new NewTransaction(
                credit.getDate(),
                "Dividend glsif",
                null,
                List.of(
                    new NewTransaction.Line("ocbc savings", credit.getAmount(), credit.getLabel()),
                    new NewTransaction.Line("life insurance", BigDecimal.ZERO, null, fund))),
            "Investment Income"));

    assertThat(plan.toMarkdown())
        .contains(
            "| 2026-12-28 | 50.25 | ocbc savings | Dividend glsif |  |  |  |"
                + " Investment Income, fund in life insurance | GREAT EASTERN LIFE |")
        .doesNotContain("transfer to");
  }

  @Test
  void stillListsATransferToAnAccountThatIsNotDownloaded() {
    ImportPlan plan = new ImportPlan();
    Transaction repayment = tx("REF5 Loan Principal Repayment", "-400");
    plan.addReady(
        new ImportPlan.Ready(
            "ocbc funds",
            repayment,
            new NewTransaction(
                repayment.getDate(),
                "Loan Principal Repayment",
                null,
                List.of(
                    new NewTransaction.Line("ocbc funds", new BigDecimal("-400"), "REF5"),
                    new NewTransaction.Line("ocbc loan", new BigDecimal("400"), null))),
            null));

    assertThat(plan.toMarkdown()).contains("| → transfer to ocbc loan |");
  }

  @Test
  void remembersTheAccountsACreditWasLeftOutOf() {
    ImportPlan plan = new ImportPlan();
    assertThat(plan.getHeldAccounts()).isEmpty();
    assertThat(plan.getHeldCredits()).isZero();

    plan.hold("ocbc savings");
    plan.hold("ocbc savings");

    assertThat(plan.getHeldAccounts()).containsExactly("ocbc savings");
    assertThat(plan.getHeldCredits()).isEqualTo(2);
  }

  @Test
  void listsTheEntriesToMarkAsMatched() {
    ImportPlan plan = new ImportPlan();
    org.lolobored.banktivitysync.model.Transaction download =
        new org.lolobored.banktivitysync.model.Transaction();
    download.setDate(java.time.LocalDate.of(2026, 11, 23));
    download.setAmount(new java.math.BigDecimal("-12.50"));
    download.setLabel("ECH LOAN 1");
    plan.addMatch(
        new ImportPlan.Match(
            "checking", 7, java.time.LocalDate.of(2026, 11, 24), "loan", download));

    assertThat(plan.toMarkdown())
        .contains(
            "## Existing entries to mark as matched",
            "| 2026-11-24 | -12.50 | checking | loan | 2026-11-23 | ECH LOAN 1 |");
  }
}
