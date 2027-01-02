package org.lolobored.banktivitysync.service.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.ImportRule;
import org.lolobored.banktivitysync.model.banktivity.TransactionTemplate;
import org.lolobored.banktivitysync.service.rules.impl.RulesReportServiceImpl;

class CategorizerTest {

  private static final LocalDate SINCE = LocalDate.of(2026, 7, 1);

  private final List<Category> categories =
      List.of(
          new Category(1, "Groceries", "Food:Groceries", "G"),
          new Category(2, "Music", "Leisure:Music", "M"),
          new Category(3, "Books", "Leisure:Books", "B"),
          new Category(4, "Taxi", "Transport:Taxi", "T"),
          new Category(5, "Work Expenses", "Work Expenses", "W"),
          new Category(6, "Bar/Restaurant", "Food:Bar/Restaurant", "R"));

  private final List<TransactionTemplate> templates =
      List.of(
          new TransactionTemplate(1, "amazon", List.of("B")),
          new TransactionTemplate(2, "grab", List.of("T")),
          new TransactionTemplate(3, "transfer", List.of("SOME-ACCOUNT-UUID")),
          new TransactionTemplate(4, "7 eleven", List.of("G")),
          new TransactionTemplate(5, "dinner", List.of("R", "G")),
          new TransactionTemplate(6, "seven", List.of("G")));

  private final List<ImportRule> rules =
      List.of(
          new ImportRule(10, "AMAZON", 1, "amazon"),
          new ImportRule(11, "GRAB\\p{L}*", 2, "grab"),
          new ImportRule(12, "BILL PAYMENT", 3, "transfer"),
          new ImportRule(13, "-+[0-9][^\\p{L}]*7-ELEVEN", 4, "7 eleven"),
          new ImportRule(14, "DINNER", 5, "dinner"),
          new ImportRule(15, "7-ELEVEN-MARINA", 6, "seven"));

  private final List<BanktivityLine> lines = new ArrayList<>();

  private Categorizer categorizer() {
    RulesReport history =
        new RulesReportServiceImpl(null)
            .analyse(Map.of("acc", lines), rules, templates, categories, SINCE);
    return new Categorizer(rules, templates, categories, history);
  }

  private void line(String raw, String title, String other) {
    lines.add(
        new BanktivityLine(
            LocalDate.of(2026, 8, 1).plusDays(lines.size()),
            BigDecimal.ONE,
            title,
            List.of(other),
            raw));
  }

  @Test
  void ruleThatIsAlwaysKeptIsConfident() {
    line("-1234 7-ELEVEN-HARBOURF", "7 eleven", "Groceries");
    line("-1234 7-ELEVEN-HARBOURF", "7 eleven", "Groceries");
    line("-1234 7-ELEVEN-HARBOURF", "7 eleven", "Groceries");

    ImportSuggestion s = categorizer().suggest("-1234 7-ELEVEN-HARBOURF SGP");

    assertThat(s.payee()).isEqualTo("7 eleven");
    assertThat(s.category()).isEqualTo("Groceries");
    assertThat(s.needsReview()).isFalse();
  }

  @Test
  void learnedCategoryReplacesTheRulesOneAndIsConfidentAbove80Percent() {
    for (int i = 0; i < 9; i++) line("AMAZON MKTPLC SG", "amazon", "Music");
    line("AMAZON MKTPLC SG", "amazon", "Books");

    ImportSuggestion s = categorizer().suggest("AMAZON MKTPLC SG");

    assertThat(s.category()).isEqualTo("Music");
    assertThat(s.source()).contains("category learned: 9 of 10 kept Music");
    assertThat(s.needsReview()).isFalse();
  }

  @Test
  void learnedCategoryBelow80PercentIsFlagged() {
    for (int i = 0; i < 3; i++) line("AMAZON MKTPLC SG", "amazon", "Music");
    line("AMAZON MKTPLC SG", "amazon", "Books");

    ImportSuggestion s = categorizer().suggest("AMAZON MKTPLC SG");

    assertThat(s.category()).isEqualTo("Music");
    assertThat(s.reviewReasons()).anyMatch(r -> r.startsWith("category often changed (3 of 4"));
  }

  @Test
  void varyingCategoryKeepsTheRulesOneButIsFlagged() {
    line("GRAB RIDES", "grab", "Taxi");
    line("GRAB RIDES", "grab", "Taxi");
    line("GRAB RIDES", "grab", "Work Expenses");
    line("GRAB RIDES", "grab", "Work Expenses");
    line("GRAB RIDES", "grab", "Bar/Restaurant");
    line("GRAB RIDES", "grab", "Bar/Restaurant");

    ImportSuggestion s = categorizer().suggest("GRAB RIDES");

    assertThat(s.category()).isEqualTo("Taxi");
    assertThat(s.reviewReasons()).anyMatch(r -> r.startsWith("category varies"));
  }

  @Test
  void recentChangeOfHabitIsFlaggedEvenWhenOlderHistoryAgrees() {
    for (int i = 0; i < 20; i++) line("GRAB RIDES", "grab", "Taxi");
    for (int i = 0; i < 6; i++) line("GRAB RIDES", "grab", "Work Expenses");

    ImportSuggestion s = categorizer().suggest("GRAB RIDES");

    assertThat(s.category()).isEqualTo("Taxi");
    assertThat(s.reviewReasons())
        .anyMatch(r -> r.startsWith("recent uses disagree: grab / Work Expenses 6, grab / Taxi 4"));
  }

  @Test
  void transferGoesToTheAccountHistoryUsed() {
    line("BILL PAYMENT INB 5413", "transfer", "ocbc-card");
    line("BILL PAYMENT INB 5413", "transfer", "ocbc-card");
    line("BILL PAYMENT INB 5413", "transfer", "ocbc-card");

    ImportSuggestion s = categorizer().suggest("BILL PAYMENT INB 5413");

    assertThat(s.transferAccount()).isEqualTo("ocbc-card");
    assertThat(s.category()).isNull();
    assertThat(s.transfer()).isTrue();
  }

  @Test
  void consistentPayeeRenameIsLearned() {
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");

    assertThat(categorizer().suggest("BILL PAYMENT INB 5413").payee())
        .isEqualTo("credit card payment");
  }

  @Test
  void splitTemplateHasNoCategoryAndIsFlagged() {
    ImportSuggestion s = categorizer().suggest("DINNER AT HOME");

    assertThat(s.payee()).isEqualTo("dinner");
    assertThat(s.category()).isNull();
    assertThat(s.reviewReasons()).contains("the rule's template is a split");
  }

  @Test
  void severalRulesPickTheMostUsedTemplateAndAreFlagged() {
    line("-1234 7-ELEVEN-MARINA", "seven", "Groceries");
    line("-1234 7-ELEVEN-MARINA", "seven", "Groceries");
    line("-1234 7-ELEVEN-MARINA", "seven", "Groceries");

    ImportSuggestion s = categorizer().suggest("-1234 7-ELEVEN-MARINA SGP");

    assertThat(s.payee()).isEqualTo("seven");
    assertThat(s.reviewReasons()).anyMatch(r -> r.startsWith("several rules match"));
  }

  @Test
  void learnedNewRuleIsUsedWhenNoRuleMatches() {
    line("COLD STORAGE ONLINE Singapore31 JUL 9200", "cold storage", "Groceries");
    line("COLD STORAGE ONLINE Singapore05 AUG 0150", "cold storage", "Groceries");
    line("COLD STORAGE ONLINE Singapore09 AUG 0150", "cold storage", "Groceries");

    ImportSuggestion s = categorizer().suggest("COLD STORAGE ONLINE Singapore12 DEC 0150");

    assertThat(s.payee()).isEqualTo("cold storage");
    assertThat(s.category()).isEqualTo("Groceries");
    assertThat(s.needsReview()).isFalse();
  }

  @Test
  void newRuleLearnedFromTooFewLinesIsFlagged() {
    line("COLD STORAGE ONLINE Singapore31 JUL 9200", "cold storage", "Groceries");
    line("COLD STORAGE ONLINE Singapore05 AUG 0150", "cold storage", "Groceries");

    ImportSuggestion s = categorizer().suggest("COLD STORAGE ONLINE Singapore12 DEC 0150");

    assertThat(s.category()).isEqualTo("Groceries");
    assertThat(s.reviewReasons()).contains("learned from only 2 past lines");
  }

  @Test
  void unknownTextKeepsTheBankTextAsPayeeAndIsFlagged() {
    ImportSuggestion s = categorizer().suggest("  SOME NEW SHOP SGP ");

    assertThat(s.payee()).isEqualTo("SOME NEW SHOP SGP");
    assertThat(s.category()).isNull();
    assertThat(s.reviewReasons()).contains("no rule matches");
  }

  @Test
  void lineBreaksAreDroppedLikeBanktivitysImportDoes() {
    ImportSuggestion s = categorizer().suggest("BILL\n PAYMENT INB");

    assertThat(s.payee()).isEqualTo("transfer");
  }

  @Test
  void samePartsInAnotherOrderUseTheRuleOfThePastLine() {
    line("BILL PAYMENT via PayNow-ABC to SHOP 123", "transfer", "ocbc-card");

    ImportSuggestion s = categorizer().suggest("BILL to SHOP 987via PayNow-ABC PAYMENT");

    assertThat(s.payee()).isEqualTo("transfer");
    assertThat(s.transferAccount()).isEqualTo("ocbc-card");
    assertThat(s.source()).contains("same words as a past line");
  }

  @Test
  void differentWordsDoNotUseAPastLine() {
    line("BILL PAYMENT via PayNow-ABC to SHOP 123", "transfer", "ocbc-card");

    ImportSuggestion s = categorizer().suggest("BILL to STORE 987via PayNow-ABC PAYMENT");

    assertThat(s.reviewReasons()).contains("no rule matches");
  }

  @Test
  void shortTextsAreNotMatchedByTheirLetters() {
    line("GRAB 1", "grab", "Taxi");

    assertThat(categorizer().suggest("BRAG 1").reviewReasons()).contains("no rule matches");
  }
}
