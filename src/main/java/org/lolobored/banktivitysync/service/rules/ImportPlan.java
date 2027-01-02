package org.lolobored.banktivitysync.service.rules;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.service.prices.PriceChange;

/**
 * The transactions to create in Banktivity, with the payee and category chosen for each and whether
 * it would be tagged for review. In a dry run, also the prices. Nothing is written.
 */
public class ImportPlan {

  public record Item(Transaction transaction, ImportSuggestion suggestion) {}

  /** Both sides of one transfer, created as a single transaction with two lines. */
  public record Transfer(
      String fromAccount, Transaction from, String toAccount, Transaction to, String payee) {}

  /**
   * A downloaded side of a transfer that Banktivity already has, entered from the other account.
   */
  public record AlreadyThere(
      String account, Transaction transaction, String otherAccount, LocalDate existingDate) {}

  /** A downloaded transaction that is an occurrence of a schedule in Banktivity. */
  public record Scheduled(
      String account, Transaction transaction, String title, List<Long> scheduleIds) {}

  /**
   * An investment account's entry, or a dividend paid into a bank account, which needs no rules or
   * pairing.
   *
   * @param category a category name, or null when it has none
   */
  public record Ready(
      String account, Transaction transaction, NewTransaction toCreate, String category) {}

  /** An uncleared entry to mark as matched, and the download that confirms it. */
  public record Match(
      String account, long lineId, LocalDate date, String title, Transaction transaction) {}

  /** Banktivity stores a price as a binary float, where 61.63 can be 61.62999…95. */
  private static final MathContext STORED_PRICE = new MathContext(10);

  private final List<PriceChange> prices = new ArrayList<>();
  private final List<Ready> ready = new ArrayList<>();
  private final List<Match> matches = new ArrayList<>();
  private final Map<String, List<String>> notes = new LinkedHashMap<>();
  private final List<Scheduled> scheduled = new ArrayList<>();
  private final Map<String, String> currencyByAccount = new HashMap<>();
  private final List<Transfer> transfers = new ArrayList<>();
  private final List<AlreadyThere> alreadyThere = new ArrayList<>();
  private final Map<String, List<Item>> itemsByAccount = new LinkedHashMap<>();
  private final Map<String, String> errors = new LinkedHashMap<>();
  private final Set<String> notDownloaded = new HashSet<>();
  private final Set<String> heldAccounts = new HashSet<>();
  private int heldCredits;
  private int heldTrades;

  public void add(String banktivityAccount, Transaction tx, ImportSuggestion suggestion) {
    itemsByAccount
        .computeIfAbsent(banktivityAccount, a -> new ArrayList<>())
        .add(new Item(tx, suggestion));
  }

  public void account(String banktivityAccount, String currency) {
    currencyByAccount.put(banktivityAccount, currency);
    itemsByAccount.computeIfAbsent(banktivityAccount, a -> new ArrayList<>());
  }

  /** An account of an enabled bank that this run has nothing for, such as when its bank failed. */
  public void notDownloaded(String banktivityAccount) {
    notDownloaded.add(banktivityAccount);
  }

  public Set<String> getNotDownloaded() {
    return notDownloaded;
  }

  /** A credit was left out of this account, to check by hand. */
  public void hold(String banktivityAccount) {
    heldAccounts.add(banktivityAccount);
    heldCredits++;
  }

  /** How many credits were left out. */
  public int getHeldCredits() {
    return heldCredits;
  }

  /**
   * Notes a purchase, fee or reinvested dividend of a policy that is left out, for the user to
   * check.
   */
  public void holdTrade(String banktivityAccount, String text) {
    note("Not created, to check by hand: " + banktivityAccount, text);
    heldTrades++;
  }

  /** How many transactions read on the sites of policies were left out. */
  public int getHeldTrades() {
    return heldTrades;
  }

  public Set<String> getHeldAccounts() {
    return heldAccounts;
  }

  /** The accounts a later run can bring the other side of a transfer from. */
  public Set<String> accountsToPairWith() {
    Set<String> accounts = new HashSet<>(itemsByAccount.keySet());
    accounts.addAll(notDownloaded);
    return accounts;
  }

  public void error(String banktivityAccount, String error) {
    errors.put(banktivityAccount, error);
  }

  public Map<String, List<Item>> getItemsByAccount() {
    return itemsByAccount;
  }

  public void addTransfer(Transfer transfer) {
    transfers.add(transfer);
  }

  public void addAlreadyThere(AlreadyThere line) {
    alreadyThere.add(line);
  }

  public void addReady(Ready entry) {
    ready.add(entry);
  }

  public List<Ready> getReady() {
    return ready;
  }

  public void addMatch(Match match) {
    matches.add(match);
  }

  public List<Match> getMatches() {
    return matches;
  }

  /** Something to check by hand, under a title. */
  public void note(String title, String note) {
    notes.computeIfAbsent(title, t -> new ArrayList<>()).add(note);
  }

  public Map<String, List<String>> getNotes() {
    return notes;
  }

  public void addScheduled(Scheduled occurrence) {
    scheduled.add(occurrence);
  }

  public List<Scheduled> getScheduled() {
    return scheduled;
  }

  public List<Transfer> getTransfers() {
    return transfers;
  }

  public List<AlreadyThere> getAlreadyThere() {
    return alreadyThere;
  }

  /** The prices a run would write, with the unchanged ones it would leave out. */
  public void prices(List<PriceChange> changes) {
    prices.addAll(changes);
  }

  /** The account's currency, or null when unknown. */
  public String currency(String banktivityAccount) {
    return currencyByAccount.get(banktivityAccount);
  }

  public Map<String, String> getErrors() {
    return errors;
  }

  public String toMarkdown() {
    StringBuilder md = new StringBuilder("# Import plan (dry run)\n\n");
    md.append("Generated ")
        .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
        .append(
            ". What an import would create in Banktivity after duplicate detection."
                + " **Nothing was written.**\n\n");
    if (!itemsByAccount.isEmpty() || !transfers.isEmpty() || !ready.isEmpty()) {
      md.append(
          "| Banktivity account | Would create | Confident | To check |\n|---|---:|---:|---:|\n");
    }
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
    if (!transfers.isEmpty()) {
      md.append("| *Transfers (both sides)* | ")
          .append(transfers.size())
          .append(" | ")
          .append(transfers.size())
          .append(" | 0 |\n");
    }
    if (!ready.isEmpty()) {
      md.append("| *Investment entries* | ")
          .append(ready.size())
          .append(" | ")
          .append(ready.size())
          .append(" | 0 |\n");
    }
    errors.forEach((account, error) ->
        md.append("\n**").append(account).append(": no plan.** ").append(esc(error)).append("\n"));

    appendNotes(md);
    appendPrices(md);
    appendMatches(md);
    appendReady(md);
    appendTransfers(md);
    appendAlreadyThere(md);
    appendScheduled(md);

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
                : s.transfer()
                    ? "→ transfer"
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

  private void appendNotes(StringBuilder md) {
    notes.forEach((title, lines) -> {
      md.append("\n## ").append(title).append("\n\n");
      lines.forEach(l -> md.append("- ").append(esc(l)).append("\n"));
    });
  }

  private void appendPrices(StringBuilder md) {
    if (prices.isEmpty()) return;
    md.append("\n## Prices\n\n");
    md.append("Would be written to Banktivity's price history, except the unchanged ones: the");
    md.append(" same as the price before them. `?`: Banktivity's price couldn't be read.\n\n");
    md.append("| Security | Date | In Banktivity | New price |\n|---|---|---:|---:|\n");
    for (PriceChange p : prices) {
      md.append("| ")
          .append(esc(p.symbol()))
          .append(" | ")
          .append(p.date())
          .append(" | ")
          .append(before(p))
          .append(" | ")
          .append(p.unchanged() ? "unchanged" : p.price().toPlainString())
          .append(" |\n");
    }
  }

  private static String before(PriceChange change) {
    if (change.readFailure() != null) return "?";
    BigDecimal stored = change.before();
    if (stored == null) return "-";
    return stored.precision() <= STORED_PRICE.getPrecision()
        ? stored.toPlainString()
        : stored.round(STORED_PRICE).stripTrailingZeros().toPlainString();
  }

  private void appendMatches(StringBuilder md) {
    if (matches.isEmpty()) return;
    md.append("\n## Existing entries to mark as matched\n\n");
    md.append("You entered these before the bank showed them. Each would be cleared and shown as");
    md.append(" *MATCHED*, and nothing else of it would change.\n\n");
    md.append("| Date | Amount | Account | Title | Bank date | Bank description |\n");
    md.append("|---|---:|---|---|---|---|\n");
    for (Match m : matches) {
      md.append("| ")
          .append(m.date())
          .append(" | ")
          .append(m.transaction().getAmount().toPlainString())
          .append(" | ")
          .append(esc(m.account()))
          .append(" | ")
          .append(esc(m.title()))
          .append(" | ")
          .append(m.transaction().getDate())
          .append(" | ")
          .append(esc(m.transaction().getLabel()))
          .append(" |\n");
    }
  }

  private void appendReady(StringBuilder md) {
    if (ready.isEmpty()) return;
    md.append("\n## Investment entries\n\n");
    md.append("| Date | Amount | Account | Title | Units | Price | Fee |");
    md.append(" Category or other account | Bank reference |\n");
    md.append("|---|---:|---|---|---:|---:|---:|---|---|\n");
    for (Ready r : ready) {
      List<NewTransaction.Line> lines = r.toCreate().lines();
      NewTransaction.Security security = lines.get(0).security();
      boolean trade = security != null && security.units() != null;
      String other = r.category() != null ? r.category() : "";
      if (lines.size() > 1) {
        String account = lines.get(1).account();
        // the second line is the fund's when a dividend's cash goes to another account
        other =
            lines.get(1).security() != null
                ? other + ", fund in " + account
                : "→ transfer to " + account;
      }
      md.append("| ")
          .append(r.toCreate().date())
          .append(" | ")
          .append(lines.get(0).amount().toPlainString())
          .append(" | ")
          .append(esc(r.account()))
          .append(" | ")
          .append(esc(r.toCreate().title()))
          .append(" | ")
          .append(trade ? security.units().toPlainString() : "")
          .append(" | ")
          .append(trade ? security.price().toPlainString() : "")
          .append(" | ")
          .append(trade ? security.fee().toPlainString() : "")
          .append(" | ")
          .append(other)
          .append(" | ")
          .append(esc(r.transaction().getLabel()))
          .append(" |\n");
    }
  }

  private void appendTransfers(StringBuilder md) {
    if (transfers.isEmpty()) return;
    md.append("\n## Transfers between your accounts\n\n");
    md.append("Both sides were downloaded. Each would be created once, with a line in each");
    md.append(" account that keeps its own bank description.\n\n");
    md.append("| Date | Amount | From | To | Payee | Bank description (from) |");
    md.append(" Bank description (to) |\n|---|---:|---|---|---|---|---|\n");
    for (Transfer t : transfers) {
      String date = t.from().getDate().toString();
      if (!t.from().getDate().equals(t.to().getDate())) date += " (to: " + t.to().getDate() + ")";
      md.append("| ")
          .append(date)
          .append(" | ")
          .append(t.to().getAmount().toPlainString())
          .append(" | ")
          .append(esc(t.fromAccount()))
          .append(" | ")
          .append(esc(t.toAccount()))
          .append(" | ")
          .append(esc(t.payee()))
          .append(" | ")
          .append(esc(t.from().getLabel()))
          .append(" | ")
          .append(esc(t.to().getLabel()))
          .append(" |\n");
    }
  }

  private void appendAlreadyThere(StringBuilder md) {
    if (alreadyThere.isEmpty()) return;
    md.append("\n## Transfers already in Banktivity\n\n");
    md.append("Entered earlier from the other account, so these would not be created again.\n\n");
    md.append("| Date | Amount | Account | Bank description | Other account |");
    md.append(" Date in Banktivity |\n|---|---:|---|---|---|---|\n");
    for (AlreadyThere a : alreadyThere) {
      md.append("| ")
          .append(a.transaction().getDate())
          .append(" | ")
          .append(a.transaction().getAmount().toPlainString())
          .append(" | ")
          .append(esc(a.account()))
          .append(" | ")
          .append(esc(a.transaction().getLabel()))
          .append(" | ")
          .append(esc(a.otherAccount()))
          .append(" | ")
          .append(a.existingDate())
          .append(" |\n");
    }
  }

  private void appendScheduled(StringBuilder md) {
    if (scheduled.isEmpty()) return;
    md.append("\n## Scheduled transactions\n\n");
    md.append("Same amount and payee as a schedule in Banktivity. These are also listed with the");
    md.append(" transactions above or below. The schedule itself isn't changed.\n\n");
    md.append("| Date | Amount | Account | Bank description | Schedule | Schedule id |\n");
    md.append("|---|---:|---|---|---|---|\n");
    for (Scheduled s : scheduled) {
      md.append("| ")
          .append(s.transaction().getDate())
          .append(" | ")
          .append(s.transaction().getAmount().toPlainString())
          .append(" | ")
          .append(esc(s.account()))
          .append(" | ")
          .append(esc(s.transaction().getLabel()))
          .append(" | ")
          .append(esc(s.title()))
          .append(" | ")
          .append(s.scheduleIds().stream().map(String::valueOf).collect(Collectors.joining(" or ")))
          .append(" |\n");
    }
  }

  private static String esc(String text) {
    if (text == null || text.isEmpty()) return "*(empty)*";
    return text.replace("|", "\\|").replaceAll("\\s+", " ").trim();
  }
}
