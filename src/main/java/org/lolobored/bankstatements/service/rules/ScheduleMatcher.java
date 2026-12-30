package org.lolobored.bankstatements.service.rules;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.ScheduledTransaction;
import org.lolobored.bankstatements.model.banktivity.TransactionTemplate;

/**
 * Recognises the downloaded transactions of an {@link ImportPlan} that are occurrences of a
 * schedule in Banktivity: same amount, and same payee or both transfers. banktivity-cli gives
 * neither the account's name nor the date the schedule is next due, so those can't be checked.
 */
public final class ScheduleMatcher {

  private ScheduleMatcher() {}

  /**
   * Records each match in the plan, and gives it the schedule's payee and category. A transfer
   * keeps its suggestion, as the schedule doesn't name the other account: {@link TransferPairer}
   * finds it. Must run before the pairing, which moves transactions out of the plan's items.
   */
  public static void match(
      ImportPlan plan,
      List<ScheduledTransaction> schedules,
      List<TransactionTemplate> templates,
      List<Category> categories) {
    List<ScheduledTransaction> latest = latestRevisions(schedules);
    Map<Long, TransactionTemplate> templateById =
        templates.stream().collect(Collectors.toMap(TransactionTemplate::id, t -> t, (a, b) -> a));
    Map<String, String> categoryByUniqueId = new HashMap<>();
    categories.forEach(c -> categoryByUniqueId.put(c.uniqueId(), c.name()));

    plan.getItemsByAccount()
        .replaceAll((account, items) -> {
          List<ImportPlan.Item> updated = new ArrayList<>();
          for (ImportPlan.Item item : items) {
            ImportSuggestion s = item.suggestion();
            List<ScheduledTransaction> matches =
                latest.stream()
                    .filter(x -> x.amount().compareTo(item.transaction().getAmount()) == 0)
                    .filter(x ->
                        (s.payee() != null && x.title().equalsIgnoreCase(s.payee().trim()))
                            || (s.transfer()
                                && isTransfer(
                                    templateById.get(x.templateId()), categoryByUniqueId)))
                    .toList();
            if (matches.isEmpty()) {
              updated.add(item);
              continue;
            }
            List<Long> ids = matches.stream().map(ScheduledTransaction::id).toList();
            String title = matches.get(0).title();
            plan.addScheduled(new ImportPlan.Scheduled(account, item.transaction(), title, ids));
            List<String> scheduledCategories =
                matches.stream()
                    .map(x -> category(templateById.get(x.templateId()), categoryByUniqueId))
                    .distinct()
                    .toList();
            String category = scheduledCategories.get(0);
            if (s.transfer() || scheduledCategories.size() > 1 || category == null) {
              updated.add(item);
            } else {
              updated.add(
                  new ImportPlan.Item(
                      item.transaction(),
                      new ImportSuggestion(
                          title, category, null, false, "schedule " + ids.get(0), List.of())));
            }
          }
          return updated;
        });
  }

  /** The current revision of each schedule: changing one in Banktivity adds a newer revision. */
  private static List<ScheduledTransaction> latestRevisions(List<ScheduledTransaction> schedules) {
    return schedules.stream()
        .collect(Collectors.groupingBy(ScheduledTransaction::recurringId))
        .values()
        .stream()
        .map(r -> r.stream().max(Comparator.comparingLong(ScheduledTransaction::id)).orElseThrow())
        .sorted(Comparator.comparingLong(ScheduledTransaction::id))
        .toList();
  }

  private static boolean isTransfer(TransactionTemplate template, Map<String, String> names) {
    return template != null
        && template.lineAccountIds().size() == 1
        && !names.containsKey(template.lineAccountIds().get(0));
  }

  /** The template's category, or null for a split, a transfer or no category. */
  private static String category(TransactionTemplate template, Map<String, String> names) {
    if (template == null || template.lineAccountIds().size() != 1) return null;
    return names.get(template.lineAccountIds().get(0));
  }
}
