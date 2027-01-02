package org.lolobored.banktivitysync.service.rules.impl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.ImportRule;
import org.lolobored.banktivitysync.model.banktivity.TransactionTemplate;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.rules.RulesReport;
import org.lolobored.banktivitysync.service.rules.RulesReport.Outcome;
import org.lolobored.banktivitysync.service.rules.RulesReportService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class RulesReportServiceImpl implements RulesReportService {

  /** A suggestion needs at least this many lines behind it. */
  static final int MIN_USES = 3;

  /** A new rule needs at least this many lines with no rule behind it. */
  static final int MIN_NEW_RULE_LINES = 2;

  /** Share of a template's uses that must agree on one category to suggest it. */
  static final double MIN_SHARE = 0.6;

  /** A proposed pattern must keep at least this many letters, so it is not too generic. */
  static final int MIN_PATTERN_LETTERS = 8;

  /** How many of a template's latest uses are kept to spot a recent change of habit. */
  static final int RECENT_USES = 10;

  static final String SPLIT = "<split>";
  static final String NONE = "<none>";
  static final String TRANSFER = "<transfer>";

  private final Logger logger = LoggerFactory.getLogger(RulesReportServiceImpl.class);
  private final BanktivityService banktivityService;

  public RulesReportServiceImpl(BanktivityService banktivityService) {
    this.banktivityService = banktivityService;
  }

  @Override
  public RulesReport build(List<String> banktivityAccounts, LocalDate since) {
    Map<String, List<BanktivityLine>> lines = new LinkedHashMap<>();
    for (String account : banktivityAccounts) {
      lines.put(account, banktivityService.lines(account, since));
    }
    return analyse(
        lines,
        banktivityService.importRules(),
        banktivityService.templates(),
        banktivityService.categories(),
        since);
  }

  private record Compiled(Pattern pattern, ImportRule rule) {}

  private record Line(String account, BanktivityLine line, String category) {}

  public RulesReport analyse(
      Map<String, List<BanktivityLine>> linesByAccount,
      List<ImportRule> rules,
      List<TransactionTemplate> templates,
      List<Category> categories,
      LocalDate since) {

    RulesReport report = new RulesReport(since);

    List<Compiled> compiled = new ArrayList<>();
    int skipped = 0;
    for (ImportRule rule : rules) {
      try {
        compiled.add(new Compiled(Pattern.compile(rule.pattern()), rule));
      } catch (PatternSyntaxException e) {
        skipped++;
      }
    }
    report.setRulesSkipped(skipped);

    Map<Long, TransactionTemplate> templateById =
        templates.stream().collect(Collectors.toMap(TransactionTemplate::id, t -> t, (a, b) -> a));
    Map<String, String> categoryByUniqueId =
        categories.stream()
            .collect(Collectors.toMap(Category::uniqueId, Category::name, (a, b) -> a));
    Set<String> categoryNames = categories.stream().map(Category::name).collect(Collectors.toSet());

    // template id → category kept on each line where the template's payee was kept
    Map<Long, List<Line>> usesByTemplate = new LinkedHashMap<>();
    // (rule payee, kept payee) → template ids, for renamed payees
    Map<List<String>, List<Long>> renames = new LinkedHashMap<>();
    int cleared = 0;
    Map<Long, List<RulesReport.RecentUse>> recent = new HashMap<>();
    List<Line> noRule = new ArrayList<>();
    List<Line> allLines = new ArrayList<>();

    for (var entry : linesByAccount.entrySet()) {
      String account = entry.getKey();
      for (BanktivityLine bl : entry.getValue()) {
        if (bl.rawDetails() == null || bl.rawDetails().isBlank()) continue;
        Line line = new Line(account, bl, keptCategory(bl, categoryNames));
        allLines.add(line);
        report.getBankDescriptions().add(bl.rawDetails());

        List<TransactionTemplate> hits = new ArrayList<>();
        for (Compiled c : compiled) {
          if (c.pattern().matcher(bl.rawDetails()).find()) {
            TransactionTemplate t = templateById.get(c.rule().templateId());
            if (t != null && !hits.contains(t)) hits.add(t);
          }
        }

        Outcome outcome;
        if (hits.isEmpty()) {
          outcome = Outcome.NO_RULE;
          noRule.add(line);
        } else {
          Optional<TransactionTemplate> samePayee =
              hits.stream().filter(t -> t.title().equals(bl.title())).findFirst();
          long key = samePayee.map(TransactionTemplate::id).orElse(hits.get(0).id());
          recent
              .computeIfAbsent(key, k -> new ArrayList<>())
              .add(new RulesReport.RecentUse(bl.date(), bl.title(), line.category()));
          if (samePayee.isPresent()) {
            TransactionTemplate t = samePayee.get();
            usesByTemplate.computeIfAbsent(t.id(), k -> new ArrayList<>()).add(line);
            outcome =
                sameCategory(line.category(), templateCategory(t, categoryByUniqueId))
                    ? Outcome.RULE_RIGHT
                    : Outcome.CATEGORY_CHANGED;
          } else {
            outcome = Outcome.PAYEE_CHANGED;
            if (bl.title() == null || bl.title().isBlank()) {
              cleared++;
            } else {
              renames
                  .computeIfAbsent(List.of(hits.get(0).title(), bl.title()), k -> new ArrayList<>())
                  .add(hits.get(0).id());
            }
          }
        }
        report.count(account, outcome);
      }
    }
    report.setPayeeClearedCount(cleared);
    recent.forEach((id, outcomes) -> {
      outcomes.sort(Comparator.comparing(RulesReport.RecentUse::date).reversed());
      report
          .getRecentOutcomes()
          .put(id, List.copyOf(outcomes.subList(0, Math.min(RECENT_USES, outcomes.size()))));
    });

    // 1 and 4: template categories
    for (var e : usesByTemplate.entrySet()) {
      TransactionTemplate t = templateById.get(e.getKey());
      List<Line> uses = e.getValue();
      report.getTemplateUses().put(t.id(), uses.size());
      uses.stream()
          .map(Line::category)
          .filter(c -> c.startsWith(TRANSFER + " "))
          .collect(
              Collectors.groupingBy(c -> c.substring(TRANSFER.length() + 1), Collectors.counting()))
          .entrySet()
          .stream()
          .max(Map.Entry.comparingByValue())
          .ifPresent(top -> report.getTransferTargets().put(t.id(), top.getKey()));
      if (uses.size() < MIN_USES) continue;
      String current = templateCategory(t, categoryByUniqueId);
      Map<String, Integer> kept = countBy(uses, Line::category);
      var top = kept.entrySet().stream().max(Map.Entry.comparingByValue()).orElseThrow();
      long changed = uses.stream().filter(l -> !sameCategory(l.category(), current)).count();
      if (changed == 0) continue;
      double share = (double) top.getValue() / uses.size();
      if (share >= MIN_SHARE && !sameCategory(top.getKey(), current)) {
        LocalDate last =
            uses.stream().map(l -> l.line().date()).max(Comparator.naturalOrder()).orElseThrow();
        report
            .getCategoryUpdates()
            .add(
                new RulesReport.CategoryUpdate(
                    t.id(), t.title(), current, top.getKey(), uses.size(), kept, last));
      } else if (share < MIN_SHARE && changed >= MIN_USES) {
        report
            .getVaryingCategories()
            .add(new RulesReport.VaryingCategory(t.id(), t.title(), current, kept));
      }
    }
    report
        .getCategoryUpdates()
        .sort(Comparator.comparingInt(RulesReport.CategoryUpdate::uses).reversed());
    report
        .getVaryingCategories()
        .sort(
            Comparator.comparingInt((RulesReport.VaryingCategory v) ->
                    v.keptCategories().values().stream().mapToInt(Integer::intValue).sum())
                .reversed());

    // 3: payee renames
    for (var e : renames.entrySet()) {
      if (e.getValue().size() < MIN_USES) continue;
      report
          .getPayeeRenames()
          .add(
              new RulesReport.PayeeRename(
                  e.getKey().get(0),
                  e.getKey().get(1),
                  e.getValue().size(),
                  e.getValue().stream().distinct().toList()));
    }
    report
        .getPayeeRenames()
        .sort(Comparator.comparingInt(RulesReport.PayeeRename::count).reversed());

    // 2 and 5: lines with no rule
    Map<String, List<Line>> byMerchant = new LinkedHashMap<>();
    for (Line l : noRule) {
      byMerchant.computeIfAbsent(groupKey(l), k -> new ArrayList<>()).add(l);
    }
    for (List<Line> group : byMerchant.values()) {
      String pattern =
          group.size() >= MIN_NEW_RULE_LINES
              ? commonPrefixPattern(group.stream().map(l -> l.line().rawDetails()).toList())
              : null;
      if (pattern == null) {
        group.forEach(l ->
            report
                .getUnmatched()
                .add(
                    new RulesReport.Unmatched(
                        l.account(),
                        l.line().date(),
                        l.line().rawDetails(),
                        l.line().title(),
                        l.category())));
        continue;
      }
      String payee = group.get(0).line().title();
      Pattern p = Pattern.compile(pattern);
      int others =
          (int)
              allLines.stream()
                  .filter(l -> p.matcher(l.line().rawDetails()).find())
                  .filter(l -> !l.line().title().equals(payee))
                  .count();
      report
          .getNewRules()
          .add(
              new RulesReport.NewRule(
                  pattern,
                  payee,
                  group.get(0).category(),
                  group.size(),
                  group.stream().map(l -> l.line().rawDetails()).distinct().limit(3).toList(),
                  others));
    }
    report.getNewRules().sort(Comparator.comparingInt(RulesReport.NewRule::count).reversed());
    report.getUnmatched().sort(Comparator.comparing(RulesReport.Unmatched::date).reversed());

    logger.info(
        "Rules report: {} lines, {} category updates, {} new rules, {} payee renames",
        allLines.size(),
        report.getCategoryUpdates().size(),
        report.getNewRules().size(),
        report.getPayeeRenames().size());
    return report;
  }

  static String keptCategory(BanktivityLine line, Set<String> categoryNames) {
    List<String> others = line.otherAccounts();
    if (others.isEmpty()) return NONE;
    if (others.size() > 1) return SPLIT;
    return categoryNames.contains(others.get(0)) ? others.get(0) : TRANSFER + " " + others.get(0);
  }

  static String templateCategory(TransactionTemplate t, Map<String, String> categoryByUniqueId) {
    List<String> ids = t.lineAccountIds();
    if (ids.isEmpty()) return NONE;
    if (ids.size() > 1) return SPLIT;
    return categoryByUniqueId.getOrDefault(ids.get(0), TRANSFER);
  }

  /** A template pointing at an account (transfer) agrees with any kept transfer. */
  static boolean sameCategory(String kept, String template) {
    if (kept.equals(template)) return true;
    return template.equals(TRANSFER) && kept.startsWith(TRANSFER);
  }

  /**
   * Lines with no rule that were given the same payee and category, and whose descriptions start
   * with the same two words, are candidates for one new rule.
   */
  private static String groupKey(Line l) {
    String start =
        Arrays.stream(l.line().rawDetails().toLowerCase().split("[^\\p{L}]+"))
            .filter(w -> !w.isEmpty())
            .limit(2)
            .collect(Collectors.joining(" "));
    return l.line().title() + "\u0000" + l.category() + "\u0000" + start;
  }

  /**
   * The longest start every description shares, cut before the first digit (dates and references
   * vary), as an escaped regex; null if it keeps fewer than {@link #MIN_PATTERN_LETTERS} letters.
   */
  static String commonPrefixPattern(List<String> raws) {
    String prefix = raws.get(0);
    for (String raw : raws) {
      int i = 0;
      while (i < prefix.length() && i < raw.length() && prefix.charAt(i) == raw.charAt(i)) i++;
      prefix = prefix.substring(0, i);
    }
    int digit = 0;
    while (digit < prefix.length() && !Character.isDigit(prefix.charAt(digit))) digit++;
    prefix = prefix.substring(0, digit).stripTrailing();
    long letters = prefix.chars().filter(Character::isLetter).count();
    if (letters < MIN_PATTERN_LETTERS) return null;
    return prefix.replaceAll("[\\\\.^$|?*+()\\[\\]{}]", "\\\\$0");
  }

  private static <T> Map<String, Integer> countBy(
      List<T> items, java.util.function.Function<T, String> key) {
    Map<String, Integer> counts = new HashMap<>();
    for (T item : items) counts.merge(key.apply(item), 1, Integer::sum);
    return counts;
  }
}
