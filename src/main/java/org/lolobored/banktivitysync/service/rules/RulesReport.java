package org.lolobored.banktivitysync.service.rules;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Read-only comparison of what Banktivity's import rules suggest with what was finally kept on
 * imported transactions, with the rule changes that would have saved the manual edits.
 */
public class RulesReport {

  public enum Outcome {
    RULE_RIGHT("A rule set the final payee and category"),
    CATEGORY_CHANGED("A rule set the payee, the category was changed"),
    PAYEE_CHANGED("A rule set a payee that was changed"),
    NO_RULE("No rule matched");

    final String label;

    Outcome(String label) {
      this.label = label;
    }
  }

  /** What a transaction ended up with, for a template it matched. */
  public record RecentUse(LocalDate date, String payee, String category) {}

  /** A rule's template whose default category is not the one usually kept. */
  public record CategoryUpdate(
      long templateId,
      String payee,
      String currentCategory,
      String suggestedCategory,
      int uses,
      Map<String, Integer> keptCategories,
      LocalDate lastUse) {}

  /** A payee whose category changes from one transaction to the next. */
  public record VaryingCategory(
      long templateId, String payee, String currentCategory, Map<String, Integer> keptCategories) {}

  /** A rule whose payee is consistently renamed to another one. */
  public record PayeeRename(
      String rulePayee, String keptPayee, int count, List<Long> templateIds) {}

  /** Lines that no rule matches but that were always given the same payee and category. */
  public record NewRule(
      String proposedPattern,
      String payee,
      String category,
      int count,
      List<String> examples,
      int otherPayeesMatched) {}

  /** A line no rule matched and that fits no new-rule suggestion. */
  public record Unmatched(
      String account, LocalDate date, String rawDetails, String payee, String category) {}

  private final LocalDate since;
  private final Map<String, Map<Outcome, Integer>> outcomes = new LinkedHashMap<>();
  private final List<CategoryUpdate> categoryUpdates = new ArrayList<>();
  private final List<VaryingCategory> varyingCategories = new ArrayList<>();
  private final List<PayeeRename> payeeRenames = new ArrayList<>();
  private int payeeClearedCount;
  private final List<NewRule> newRules = new ArrayList<>();
  private final List<Unmatched> unmatched = new ArrayList<>();
  private int rulesSkipped;
  // not rendered: used to choose payee and category for new transactions
  private final Map<Long, Integer> templateUses = new java.util.HashMap<>();
  private final Map<Long, String> transferTargets = new java.util.HashMap<>();
  private final Map<Long, List<RecentUse>> recentOutcomes = new java.util.HashMap<>();

  private final List<String> bankDescriptions = new ArrayList<>();

  public RulesReport(LocalDate since) {
    this.since = since;
  }

  public void count(String account, Outcome outcome) {
    outcomes.computeIfAbsent(account, a -> new LinkedHashMap<>()).merge(outcome, 1, Integer::sum);
  }

  public Map<String, Map<Outcome, Integer>> getOutcomes() {
    return outcomes;
  }

  public List<CategoryUpdate> getCategoryUpdates() {
    return categoryUpdates;
  }

  public List<VaryingCategory> getVaryingCategories() {
    return varyingCategories;
  }

  public List<PayeeRename> getPayeeRenames() {
    return payeeRenames;
  }

  public int getPayeeClearedCount() {
    return payeeClearedCount;
  }

  public void setPayeeClearedCount(int payeeClearedCount) {
    this.payeeClearedCount = payeeClearedCount;
  }

  public List<NewRule> getNewRules() {
    return newRules;
  }

  public List<Unmatched> getUnmatched() {
    return unmatched;
  }

  /** How many analysed lines kept each template's payee. */
  public Map<Long, Integer> getTemplateUses() {
    return templateUses;
  }

  /** For templates that make a transfer: the account most often on the other side. */
  public Map<Long, String> getTransferTargets() {
    return transferTargets;
  }

  /** The bank's description of every analysed line. */
  public List<String> getBankDescriptions() {
    return bankDescriptions;
  }

  /** For each template, the latest outcomes of lines it matched, newest first. */
  public Map<Long, List<RecentUse>> getRecentOutcomes() {
    return recentOutcomes;
  }

  public int getRulesSkipped() {
    return rulesSkipped;
  }

  public void setRulesSkipped(int rulesSkipped) {
    this.rulesSkipped = rulesSkipped;
  }

  public String toMarkdown() {
    StringBuilder md = new StringBuilder();
    md.append("# Import rules report\n\n");
    md.append("Generated ")
        .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
        .append(" from imported transactions since ")
        .append(since)
        .append(". Read-only: nothing was changed in Banktivity.\n\n");

    md.append("## What happened after import\n\n| Account |");
    for (Outcome o : Outcome.values()) md.append(" ").append(o.label).append(" |");
    md.append(" Lines |\n|---|");
    for (int i = 0; i <= Outcome.values().length; i++) md.append("---:|");
    md.append("\n");
    Map<Outcome, Integer> total = new LinkedHashMap<>();
    for (var e : outcomes.entrySet()) {
      appendOutcomeRow(md, e.getKey(), e.getValue());
      e.getValue().forEach((o, n) -> total.merge(o, n, Integer::sum));
    }
    if (outcomes.size() > 1) appendOutcomeRow(md, "**All**", total);
    if (rulesSkipped > 0) {
      md.append("\n")
          .append(rulesSkipped)
          .append(" rule(s) use regex syntax Java can't read and were left out.\n");
    }

    md.append("\n## 1. Rules whose default category is out of date (")
        .append(categoryUpdates.size())
        .append(")\n\n");
    md.append(
        "The payee is right, but the category kept on most transactions is not the rule's."
            + " Changing the template's category would have saved these edits.\n\n");
    if (!categoryUpdates.isEmpty()) {
      md.append(
          "| Template | Payee | Rule's category | Suggested | Kept on | Last use |\n"
              + "|---:|---|---|---|---|---|\n");
      for (CategoryUpdate u : categoryUpdates) {
        int top = u.keptCategories().getOrDefault(u.suggestedCategory(), 0);
        md.append("| ")
            .append(u.templateId())
            .append(" | ")
            .append(esc(u.payee()))
            .append(" | ")
            .append(esc(u.currentCategory()))
            .append(" | **")
            .append(esc(u.suggestedCategory()))
            .append("** | ")
            .append(top)
            .append(" of ")
            .append(u.uses())
            .append(" (")
            .append(counts(u.keptCategories()))
            .append(") | ")
            .append(u.lastUse())
            .append(" |\n");
      }
    }

    md.append("\n## 2. Lines with no rule that could get one (")
        .append(newRules.size())
        .append(")\n\n");
    md.append(
        "No rule matches these, yet they were always given the same payee and category. The"
            + " proposed pattern is the start their descriptions share.\n\n");
    if (!newRules.isEmpty()) {
      md.append("| Proposed pattern | Payee | Category | Lines | Example | Warning |\n");
      md.append("|---|---|---|---:|---|---|\n");
      for (NewRule n : newRules) {
        md.append("| `")
            .append(n.proposedPattern().replace("|", "\\|"))
            .append("` | ")
            .append(esc(n.payee()))
            .append(" | ")
            .append(esc(n.category()))
            .append(" | ")
            .append(n.count())
            .append(" | ")
            .append(esc(n.examples().get(0)))
            .append(" | ")
            .append(
                n.otherPayeesMatched() > 0
                    ? "⚠ also matches " + n.otherPayeesMatched() + " line(s) with another payee"
                    : "")
            .append(" |\n");
      }
    }

    md.append("\n## 3. Rules whose payee is always renamed (")
        .append(payeeRenames.size())
        .append(")\n\n");
    if (!payeeRenames.isEmpty()) {
      md.append("| Rule's payee | Renamed to | Times | Templates |\n|---|---|---:|---|\n");
      for (PayeeRename p : payeeRenames) {
        md.append("| ")
            .append(esc(p.rulePayee()))
            .append(" | **")
            .append(esc(p.keptPayee()))
            .append("** | ")
            .append(p.count())
            .append(" | ")
            .append(p.templateIds().stream().map(String::valueOf).collect(Collectors.joining(", ")))
            .append(" |\n");
      }
    }
    if (payeeClearedCount > 0) {
      md.append("\n")
          .append(payeeClearedCount)
          .append(
              " line(s) had their payee cleared to empty, usually a transfer matched with the"
                  + " other account's side. Not a rule problem.\n");
    }

    md.append("\n## 4. Payees whose category varies (")
        .append(varyingCategories.size())
        .append(")\n\n");
    md.append(
        "No single category fits, so a rule can't fix these: the description doesn't say which"
            + " one applies.\n\n");
    if (!varyingCategories.isEmpty()) {
      md.append("| Template | Payee | Rule's category | Kept categories |\n|---:|---|---|---|\n");
      for (VaryingCategory v : varyingCategories) {
        md.append("| ")
            .append(v.templateId())
            .append(" | ")
            .append(esc(v.payee()))
            .append(" | ")
            .append(esc(v.currentCategory()))
            .append(" | ")
            .append(counts(v.keptCategories()))
            .append(" |\n");
      }
    }

    md.append("\n## 5. Other lines with no rule (").append(unmatched.size()).append(")\n\n");
    if (!unmatched.isEmpty()) {
      md.append(
          "| Account | Date | Bank description | Payee | Category |\n|---|---|---|---|---|\n");
      for (Unmatched u : unmatched) {
        md.append("| ")
            .append(esc(u.account()))
            .append(" | ")
            .append(u.date())
            .append(" | ")
            .append(esc(u.rawDetails()))
            .append(" | ")
            .append(esc(u.payee()))
            .append(" | ")
            .append(esc(u.category()))
            .append(" |\n");
      }
    }
    return md.toString();
  }

  private static void appendOutcomeRow(StringBuilder md, String account, Map<Outcome, Integer> c) {
    int lines = c.values().stream().mapToInt(Integer::intValue).sum();
    md.append("| ").append(account).append(" |");
    for (Outcome o : Outcome.values()) {
      int n = c.getOrDefault(o, 0);
      md.append(" ")
          .append(n)
          .append(String.format(" (%.0f%%)", lines == 0 ? 0.0 : 100.0 * n / lines))
          .append(" |");
    }
    md.append(" ").append(lines).append(" |\n");
  }

  private static String counts(Map<String, Integer> counts) {
    return counts.entrySet().stream()
        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
        .map(e -> esc(e.getKey()) + " " + e.getValue())
        .collect(Collectors.joining(", "));
  }

  private static String esc(String text) {
    if (text == null || text.isEmpty()) return "*(empty)*";
    return text.replace("|", "\\|").replaceAll("\\s+", " ").trim();
  }
}
