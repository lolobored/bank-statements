package org.lolobored.bankstatements.service.rules;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ImportRule;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;

/**
 * Chooses payee and category for a bank description the way a Banktivity import would (import rules
 * and their templates), corrected by what was learned from recent history (a {@link RulesReport}),
 * and says when the choice should be reviewed.
 */
public class Categorizer {

  /** A learned category is applied without review only when this share of uses agrees. */
  public static final double CONFIDENT_SHARE = 0.8;

  /** A choice is flagged when fewer than this share of the template's latest uses agree. */
  public static final double RECENT_MIN_SHARE = 0.5;

  /** A learned new rule is applied without review only with this many lines behind it. */
  public static final int CONFIDENT_NEW_RULE_LINES = 3;

  /** Descriptions with fewer letters than this are never matched by their letters alone. */
  static final int MIN_LETTERS = 10;

  private static final String SPLIT = "<split>";
  private static final String TRANSFER = "<transfer>";

  private record Compiled(Pattern pattern, long templateId) {}

  private record Learned(Pattern pattern, RulesReport.NewRule rule) {}

  private final List<Compiled> rules = new ArrayList<>();
  private final List<Learned> learnedRules = new ArrayList<>();
  private final Map<Long, TransactionTemplate> templates = new HashMap<>();
  private final Map<String, String> categoryByUniqueId = new HashMap<>();
  private final Map<Long, RulesReport.CategoryUpdate> categoryUpdates = new HashMap<>();
  private final Map<Long, RulesReport.VaryingCategory> varying = new HashMap<>();
  private final Map<Long, RulesReport.PayeeRename> renames = new HashMap<>();
  private final Map<String, List<String>> pastDescriptionsByLetters = new HashMap<>();
  private final Map<Long, Integer> templateUses;
  private final Map<Long, String> transferTargets;
  private final Map<Long, List<RulesReport.RecentUse>> recentOutcomes;

  public Categorizer(
      List<ImportRule> importRules,
      List<TransactionTemplate> templateList,
      List<Category> categories,
      RulesReport history) {
    for (ImportRule rule : importRules) {
      try {
        rules.add(new Compiled(Pattern.compile(rule.pattern()), rule.templateId()));
      } catch (PatternSyntaxException e) {
        // reported by the rules report
      }
    }
    templateList.forEach(t -> templates.put(t.id(), t));
    categories.forEach(c -> categoryByUniqueId.put(c.uniqueId(), c.name()));
    history.getCategoryUpdates().forEach(u -> categoryUpdates.put(u.templateId(), u));
    history.getVaryingCategories().forEach(v -> varying.put(v.templateId(), v));
    for (RulesReport.PayeeRename r : history.getPayeeRenames()) {
      // a rename is only learned for a template that is always renamed the same way
      if (r.templateIds().size() == 1) renames.put(r.templateIds().get(0), r);
    }
    for (RulesReport.NewRule n : history.getNewRules()) {
      if (n.otherPayeesMatched() == 0)
        learnedRules.add(new Learned(Pattern.compile(n.proposedPattern()), n));
    }
    for (String past : history.getBankDescriptions()) {
      pastDescriptionsByLetters
          .computeIfAbsent(sortedLetters(past), k -> new ArrayList<>())
          .add(past);
    }
    templateUses = history.getTemplateUses();
    transferTargets = history.getTransferTargets();
    recentOutcomes = history.getRecentOutcomes();
  }

  public ImportSuggestion suggest(String bankDescription) {
    List<String> review = new ArrayList<>();
    // Banktivity's import drops line breaks, and its rules are learned from the result
    String raw = bankDescription == null ? "" : bankDescription.replaceAll("\\R", "");

    List<TransactionTemplate> hits = matchingTemplates(raw);
    boolean reordered = false;
    if (hits.isEmpty()) {
      hits = templatesOfReorderedPastLine(raw);
      reordered = !hits.isEmpty();
    }

    if (hits.isEmpty()) {
      for (Learned l : learnedRules) {
        if (l.pattern().matcher(raw).find()) {
          RulesReport.NewRule n = l.rule();
          if (n.count() < CONFIDENT_NEW_RULE_LINES) {
            review.add("learned from only " + n.count() + " past lines");
          }
          return category(
              n.payee(),
              n.category(),
              "learned: no rule, but `" + n.proposedPattern() + "` was always " + n.payee(),
              review);
        }
      }
      review.add("no rule matches");
      return new ImportSuggestion(
          raw.trim(), null, null, false, "no rule: payee is the bank's text", review);
    }

    TransactionTemplate t = hits.get(0);
    if (hits.stream().map(TransactionTemplate::title).distinct().count() > 1) {
      t =
          hits.stream()
              .max(Comparator.comparingInt(h -> templateUses.getOrDefault(h.id(), 0)))
              .orElseThrow();
      review.add(
          "several rules match: "
              + hits.stream()
                  .map(TransactionTemplate::title)
                  .distinct()
                  .collect(Collectors.joining(", ")));
    }
    StringBuilder source = new StringBuilder("rule → template ").append(t.id());
    if (reordered) source.append("; same words as a past line, in another order");

    String payee = t.title();
    RulesReport.PayeeRename rename = renames.get(t.id());
    if (rename != null) {
      payee = rename.keptPayee();
      source.append("; payee renamed as ").append(rename.count()).append(" times before");
    }

    List<String> ids = t.lineAccountIds();
    String category;
    if (ids.size() > 1) {
      review.add("the rule's template is a split");
      return new ImportSuggestion(payee, null, null, false, source.toString(), review);
    } else if (ids.isEmpty()) {
      category = null;
    } else {
      category = categoryByUniqueId.getOrDefault(ids.get(0), TRANSFER);
      // the template points at an account: history says which one
      if (category.equals(TRANSFER) && transferTargets.containsKey(t.id())) {
        category = TRANSFER + " " + transferTargets.get(t.id());
      }
    }

    RulesReport.CategoryUpdate update = categoryUpdates.get(t.id());
    if (update != null) {
      category = update.suggestedCategory();
      int kept = update.keptCategories().getOrDefault(update.suggestedCategory(), 0);
      source
          .append("; category learned: ")
          .append(kept)
          .append(" of ")
          .append(update.uses())
          .append(" kept ")
          .append(category);
      if ((double) kept / update.uses() < CONFIDENT_SHARE) {
        review.add(
            "category often changed (" + kept + " of " + update.uses() + " " + category + ")");
      }
    }
    RulesReport.VaryingCategory v = varying.get(t.id());
    if (v != null) {
      review.add(
          "category varies: "
              + v.keptCategories().entrySet().stream()
                  .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                  .map(e -> e.getKey() + " " + e.getValue())
                  .collect(Collectors.joining(", ")));
    }
    checkRecent(t.id(), payee, category, review);
    return category(payee, category, source.toString(), review);
  }

  private List<TransactionTemplate> matchingTemplates(String description) {
    List<TransactionTemplate> hits = new ArrayList<>();
    for (Compiled c : rules) {
      if (c.pattern().matcher(description).find()) {
        TransactionTemplate t = templates.get(c.templateId());
        if (t != null && !hits.contains(t)) hits.add(t);
      }
    }
    return hits;
  }

  /**
   * Some banks (OCBC) send the parts of a description in another order from one download to the
   * next, sometimes without a space between them, so a rule written for one order misses the other.
   * This applies the rules to a past line made of the same letters instead.
   */
  private List<TransactionTemplate> templatesOfReorderedPastLine(String description) {
    String letters = sortedLetters(description);
    if (letters.length() < MIN_LETTERS) return List.of();
    for (String past : pastDescriptionsByLetters.getOrDefault(letters, List.of())) {
      List<TransactionTemplate> hits = matchingTemplates(past);
      if (!hits.isEmpty()) return hits;
    }
    return List.of();
  }

  /** The description's letters in alphabetical order: the same whatever the order of its parts. */
  private static String sortedLetters(String description) {
    return description
        .toLowerCase()
        .codePoints()
        .filter(Character::isLetter)
        .sorted()
        .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
        .toString();
  }

  /**
   * Flags a choice that the template's latest uses mostly disagree with: habits change (a taxi app
   * that becomes a work expense), and older history would hide it.
   */
  private void checkRecent(long templateId, String payee, String category, List<String> review) {
    List<RulesReport.RecentUse> recent = recentOutcomes.getOrDefault(templateId, List.of());
    if (recent.size() < 3) return;
    long agree =
        recent.stream()
            .filter(o -> Objects.equals(o.payee(), payee) && sameCategory(o.category(), category))
            .count();
    if ((double) agree / recent.size() >= RECENT_MIN_SHARE) return;
    review.add(
        "recent uses disagree: "
            + recent.stream()
                .collect(
                    Collectors.groupingBy(
                        o ->
                            (o.payee().isEmpty() ? "(no payee)" : o.payee()) + " / " + o.category(),
                        Collectors.counting()))
                .entrySet()
                .stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .map(e -> e.getKey() + " " + e.getValue())
                .collect(Collectors.joining(", "))
            + " in the last "
            + recent.size());
  }

  private static boolean sameCategory(String kept, String chosen) {
    if (chosen == null) return false;
    if (kept.equals(chosen)) return true;
    return chosen.equals(TRANSFER) && kept.startsWith(TRANSFER);
  }

  private ImportSuggestion category(
      String payee, String category, String source, List<String> review) {
    if (category == null) {
      review.add("no category");
      return new ImportSuggestion(payee, null, null, false, source, review);
    }
    if (category.equals(SPLIT)) {
      review.add("split in the past");
      return new ImportSuggestion(payee, null, null, false, source, review);
    }
    if (category.startsWith(TRANSFER)) {
      String account =
          category.length() > TRANSFER.length() ? category.substring(TRANSFER.length() + 1) : null;
      return new ImportSuggestion(payee, null, account, true, source, review);
    }
    return new ImportSuggestion(payee, category, null, false, source, review);
  }
}
