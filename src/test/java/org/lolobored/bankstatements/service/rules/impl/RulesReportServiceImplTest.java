package org.lolobored.bankstatements.service.rules.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;
import org.lolobored.bankstatements.service.rules.RulesReport;
import org.lolobored.bankstatements.service.rules.RulesReport.Outcome;

class RulesReportServiceImplTest {

  private static final LocalDate SINCE = LocalDate.of(2026, 7, 1);

  private final RulesReportServiceImpl service = new RulesReportServiceImpl(null);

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
          new TransactionTemplate(4, "7 eleven", List.of("G")));

  private final List<ImportRule> rules =
      List.of(
          new ImportRule(10, "AMAZON", 1, "amazon"),
          new ImportRule(11, "GRAB\\p{L}*", 2, "grab"),
          new ImportRule(12, "BILL PAYMENT", 3, "transfer"),
          new ImportRule(13, "-+[0-9][^\\p{L}]*7-ELEVEN", 4, "7 eleven"),
          new ImportRule(14, "(unclosed", 4, "7 eleven"));

  private final List<BanktivityLine> lines = new ArrayList<>();
  private RulesReport report;

  @BeforeEach
  void setUp() {
    line("AMAZON MKTPLC SG", "amazon", "Music");
    line("AMAZON MKTPLC SG", "amazon", "Music");
    line("AMAZON MKTPLC SG", "amazon", "Music");
    line("AMAZON MKTPLC SG", "amazon", "Books");
    line("GRAB RIDES", "grab", "Taxi");
    line("GRAB RIDES", "grab", "Taxi");
    line("GRAB RIDES", "grab", "Work Expenses");
    line("GRAB RIDES", "grab", "Work Expenses");
    line("GRAB RIDES", "grab", "Bar/Restaurant");
    line("GRAB RIDES", "grab", "Bar/Restaurant");
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");
    line("BILL PAYMENT INB 5413", "credit card payment", "ocbc-card");
    line("BILL PAYMENT INB 5413", "", "ocbc-card");
    line("-1234 7-ELEVEN-HARBOURF", "7 eleven", "Groceries");
    line("-1234 7-ELEVEN-HARBOURF", "7 eleven", "Groceries");
    line("COLD STORAGE ONLINE Singapore31 JUL 9200", "cold storage", "Groceries");
    line("COLD STORAGE ONLINE Singapore05 AUG 0150", "cold storage", "Groceries");
    line("PAYNOW-FAST nespresso PIB2610132209", "transfer", "ocbc-savings");
    lines.add(
        new BanktivityLine(
            LocalDate.of(2026, 8, 1), BigDecimal.ONE, "manual", List.of("Groceries"), null));

    report = service.analyse(Map.of("acc", lines), rules, templates, categories, SINCE);
  }

  @Test
  void countsOutcomesAndSkipsManualEntriesAndBadRules() {
    assertThat(report.getOutcomes().get("acc"))
        .containsEntry(Outcome.RULE_RIGHT, 2 + 1 + 2) // 7 eleven, the Books amazon, the Taxi grabs
        .containsEntry(Outcome.CATEGORY_CHANGED, 3 + 4) // Music amazons, other grabs
        .containsEntry(Outcome.PAYEE_CHANGED, 4) // bill payments
        .containsEntry(Outcome.NO_RULE, 3);
    assertThat(report.getRulesSkipped()).isEqualTo(1);
  }

  @Test
  void suggestsCategoryUpdateWhenMostUsesAgree() {
    assertThat(report.getCategoryUpdates())
        .singleElement()
        .satisfies(u -> {
          assertThat(u.templateId()).isEqualTo(1);
          assertThat(u.currentCategory()).isEqualTo("Books");
          assertThat(u.suggestedCategory()).isEqualTo("Music");
          assertThat(u.uses()).isEqualTo(4);
        });
  }

  @Test
  void reportsVaryingCategoryWithoutSuggestion() {
    assertThat(report.getVaryingCategories())
        .singleElement()
        .satisfies(v -> {
          assertThat(v.payee()).isEqualTo("grab");
          assertThat(v.keptCategories())
              .containsEntry("Taxi", 2)
              .containsEntry("Work Expenses", 2)
              .containsEntry("Bar/Restaurant", 2);
        });
  }

  @Test
  void reportsConsistentPayeeRenameAndClearedPayees() {
    assertThat(report.getPayeeRenames())
        .singleElement()
        .satisfies(p -> {
          assertThat(p.rulePayee()).isEqualTo("transfer");
          assertThat(p.keptPayee()).isEqualTo("credit card payment");
          assertThat(p.count()).isEqualTo(3);
          assertThat(p.templateIds()).containsExactly(3L);
        });
    assertThat(report.getPayeeClearedCount()).isEqualTo(1);
  }

  @Test
  void proposesNewRuleFromSharedStart() {
    assertThat(report.getNewRules())
        .singleElement()
        .satisfies(n -> {
          assertThat(n.proposedPattern()).isEqualTo("COLD STORAGE ONLINE Singapore");
          assertThat(n.payee()).isEqualTo("cold storage");
          assertThat(n.category()).isEqualTo("Groceries");
          assertThat(n.count()).isEqualTo(2);
          assertThat(n.otherPayeesMatched()).isZero();
        });
    assertThat(report.getUnmatched())
        .singleElement()
        .satisfies(u -> assertThat(u.rawDetails()).startsWith("PAYNOW-FAST nespresso"));
  }

  @Test
  void transferTemplateAgreesWithAnyTransfer() {
    assertThat(RulesReportServiceImpl.sameCategory("<transfer> ocbc-card", "<transfer>"))
        .isTrue();
    assertThat(RulesReportServiceImpl.sameCategory("Groceries", "<transfer>")).isFalse();
    assertThat(
            RulesReportServiceImpl.keptCategory(
                new BanktivityLine(SINCE, BigDecimal.ONE, "x", List.of("a", "b"), "r"), Set.of()))
        .isEqualTo("<split>");
  }

  @Test
  void commonPrefixPatternIsEscapedAndNotTooGeneric() {
    assertThat(
            RulesReportServiceImpl.commonPrefixPattern(
                List.of("AMZN Mktp FR*NF6ZG7VP4 LUX", "AMZN Mktp FR*NF76U5VX4 LUX")))
        .isEqualTo("AMZN Mktp FR\\*NF");
    assertThat(RulesReportServiceImpl.commonPrefixPattern(List.of("OTHR abc", "OTHR xyz")))
        .isNull();
  }

  @Test
  void rendersMarkdown() {
    assertThat(report.toMarkdown())
        .contains("Read-only: nothing was changed in Banktivity")
        .contains("| 1 | amazon | Books | **Music** | 3 of 4")
        .contains("| `COLD STORAGE ONLINE Singapore` | cold storage | Groceries | 2 |")
        .contains("| transfer | **credit card payment** | 3 | 3 |")
        .contains("1 rule(s) use regex syntax Java can't read");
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
}
