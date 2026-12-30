package org.lolobored.bankstatements.service.rules;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.lolobored.bankstatements.model.Transaction;

/**
 * Dry run of a direct import: the transactions that would be created in Banktivity, with the payee
 * and category chosen for each and whether it would be tagged for review. Nothing is written.
 */
public class ImportPlan {

  public static final String REVIEW_TAG = "to-review";

  public record Item(Transaction transaction, ImportSuggestion suggestion) {}

  private final Map<String, List<Item>> itemsByAccount = new LinkedHashMap<>();
  private final Map<String, String> errors = new LinkedHashMap<>();

  public void add(String banktivityAccount, Transaction tx, ImportSuggestion suggestion) {
    itemsByAccount
        .computeIfAbsent(banktivityAccount, a -> new ArrayList<>())
        .add(new Item(tx, suggestion));
  }

  public void account(String banktivityAccount) {
    itemsByAccount.computeIfAbsent(banktivityAccount, a -> new ArrayList<>());
  }

  public void error(String banktivityAccount, String error) {
    errors.put(banktivityAccount, error);
  }

  public Map<String, List<Item>> getItemsByAccount() {
    return itemsByAccount;
  }

  public Map<String, String> getErrors() {
    return errors;
  }

  public String toMarkdown() {
    StringBuilder md = new StringBuilder("# Import plan (dry run)\n\n");
    md.append("Generated ")
        .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
        .append(
            ". What a direct import would create in Banktivity after duplicate detection."
                + " **Nothing was written.**\n\n");
    md.append("| Banktivity account | Would create | Confident | Tagged ")
        .append(REVIEW_TAG)
        .append(" |\n|---|---:|---:|---:|\n");
    for (var e : itemsByAccount.entrySet()) {
      long review = e.getValue().stream().filter(i -> i.suggestion().needsReview()).count();
      md.append("| ")
          .append(e.getKey())
          .append(" | ")
          .append(e.getValue().size())
          .append(" | ")
          .append(e.getValue().size() - review)
          .append(" | ")
          .append(review)
          .append(" |\n");
    }
    errors.forEach((account, error) ->
        md.append("\n**").append(account).append(": no plan.** ").append(esc(error)).append("\n"));

    for (var e : itemsByAccount.entrySet()) {
      if (e.getValue().isEmpty()) continue;
      md.append("\n## ").append(e.getKey()).append("\n\n");
      md.append("| Date | Amount | Bank description | Payee | Category | Review | How |\n");
      md.append("|---|---:|---|---|---|---|---|\n");
      for (Item i : e.getValue()) {
        ImportSuggestion s = i.suggestion();
        String category =
            s.transferAccount() != null
                ? "→ transfer to " + s.transferAccount()
                : s.category() != null ? s.category() : "*(none: Unknown)*";
        md.append("| ")
            .append(i.transaction().getDate())
            .append(" | ")
            .append(i.transaction().getAmount().toPlainString())
            .append(" | ")
            .append(esc(i.transaction().getLabel()))
            .append(" | ")
            .append(esc(s.payee()))
            .append(" | ")
            .append(esc(category))
            .append(" | ")
            .append(s.needsReview() ? "⚠ " + esc(String.join("; ", s.reviewReasons())) : "")
            .append(" | ")
            .append(esc(s.source()))
            .append(" |\n");
      }
    }
    return md.toString();
  }

  private static String esc(String text) {
    if (text == null || text.isEmpty()) return "*(empty)*";
    return text.replace("|", "\\|").replaceAll("\\s+", " ").trim();
  }
}
