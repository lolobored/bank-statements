package org.lolobored.bankstatements.service.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lolobored.bankstatements.model.Transaction;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ScheduledTransaction;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;

class ScheduleMatcherTest {

  private static final List<Category> CATEGORIES =
      List.of(
          new Category(1, "Misc Income", "Misc Income", "I"),
          new Category(2, "Internet", "Internet", "N"));

  private static final List<TransactionTemplate> TEMPLATES =
      List.of(
          new TransactionTemplate(1, "jane doe", List.of("I")),
          new TransactionTemplate(2, "telco", List.of("N")),
          new TransactionTemplate(3, "transfer", List.of("SOME-ACCOUNT-UUID")));

  private final ImportPlan plan = new ImportPlan();

  private static ScheduledTransaction schedule(
      long id, long recurringId, String amount, long templateId, String title) {
    return new ScheduledTransaction(id, recurringId, new BigDecimal(amount), templateId, title);
  }

  private ImportSuggestion match(
      String amount, ImportSuggestion suggestion, ScheduledTransaction... schedules) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2026, 12, 28));
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel("bank text");
    plan.add("uob-checking", tx, suggestion);
    ScheduleMatcher.match(plan, List.of(schedules), TEMPLATES, CATEGORIES);
    return plan.getItemsByAccount().get("uob-checking").get(0).suggestion();
  }

  private static ImportSuggestion guess(String payee, String category) {
    return new ImportSuggestion(
        payee, category, null, false, "rule", List.of("category often changed"));
  }

  private static ImportSuggestion transfer() {
    return new ImportSuggestion("transfer", null, "ocbc-savings", true, "rule", List.of());
  }

  @Test
  void sameAmountAndPayeeTakesTheSchedulesCategoryWithoutReview() {
    ImportSuggestion s =
        match("80.0", guess("Jane Doe", "Gifts"), schedule(10, 1, "80", 1, "jane doe"));

    assertThat(s.payee()).isEqualTo("jane doe");
    assertThat(s.category()).isEqualTo("Misc Income");
    assertThat(s.needsReview()).isFalse();
    assertThat(plan.getScheduled()).hasSize(1);
    assertThat(plan.getScheduled().get(0).scheduleIds()).containsExactly(10L);
  }

  @Test
  void sameAmountFromAnotherPayeeIsNotAMatch() {
    ImportSuggestion s =
        match("-33.30", guess("taxi", "Taxi"), schedule(11, 2, "-33.30", 2, "telco"));

    assertThat(s.category()).isEqualTo("Taxi");
    assertThat(plan.getScheduled()).isEmpty();
  }

  @Test
  void anotherAmountOrSignIsNotAMatch() {
    match(
        "500",
        transfer(),
        schedule(12, 3, "-500", 3, "transfer"),
        schedule(13, 4, "250", 3, "transfer"));

    assertThat(plan.getScheduled()).isEmpty();
  }

  @Test
  void scheduledTransferKeepsItsSuggestionForPairing() {
    ImportSuggestion s = match("-500", transfer(), schedule(12, 3, "-500", 3, "transfer"));

    assertThat(s).isEqualTo(transfer());
    assertThat(plan.getScheduled()).hasSize(1);
  }

  @Test
  void onlyTheLatestRevisionOfAScheduleCounts() {
    match(
        "-44",
        guess("telco", "Internet"),
        schedule(20, 5, "-44", 2, "telco"),
        schedule(21, 5, "-33.30", 2, "telco"));

    assertThat(plan.getScheduled()).isEmpty();
  }

  @Test
  void identicalSchedulesAreAllNamed() {
    match(
        "-1200",
        transfer(),
        schedule(30, 6, "-1200", 3, "transfer"),
        schedule(31, 7, "-1200", 3, "transfer"));

    assertThat(plan.getScheduled().get(0).scheduleIds()).containsExactly(30L, 31L);
  }

  @Test
  void transfersMatchEvenWhenTheirPayeesDiffer() {
    ImportSuggestion misspelt =
        new ImportSuggestion("tranfer", null, "broker", true, "rule", List.of());

    match("-1200", misspelt, schedule(30, 6, "-1200", 3, "transfer"));

    assertThat(plan.getScheduled()).hasSize(1);
  }
}
