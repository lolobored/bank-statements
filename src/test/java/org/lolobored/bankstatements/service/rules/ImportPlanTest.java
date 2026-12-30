package org.lolobored.bankstatements.service.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lolobored.bankstatements.model.Transaction;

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
        new ImportSuggestion("7 eleven", "Groceries", null, "rule → template 4", List.of()));
    plan.add(
        "ocbc-card",
        tx("BILL PAYMENT INB 5413", "500.00"),
        new ImportSuggestion(
            "credit card payment",
            null,
            "ocbc-savings",
            "rule → template 3",
            List.of("transfer")));
    plan.add(
        "ocbc-card",
        tx("SOME NEW SHOP", "-5.00"),
        new ImportSuggestion("SOME NEW SHOP", null, null, "no rule", List.of("no rule matches")));
    plan.account("uob-checking");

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
    plan.account("ocbc-card");
    plan.error("ocbc-card", "banktivity-cli failed");

    assertThat(plan.toMarkdown()).contains("**ocbc-card: no plan.** banktivity-cli failed");
  }
}
