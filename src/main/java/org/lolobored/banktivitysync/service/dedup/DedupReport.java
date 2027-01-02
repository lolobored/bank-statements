package org.lolobored.banktivitysync.service.dedup;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.Transaction;

/**
 * What duplicate detection decided for each account in one run, written as Markdown by {@code
 * --dedup-report} so the decisions can be reviewed.
 */
public class DedupReport {

  /** Days either side of a new transaction searched for a same-amount Banktivity entry. */
  public static final int SUSPECT_WINDOW_DAYS = 10;

  /** Ends a warning whose Banktivity line is already accounted for by another download. */
  public static final String MATCHED_ELSEWHERE = " (matched to another downloaded transaction)";

  public enum Mode {
    BANKTIVITY,
    BANKTIVITY_UNREADABLE
  }

  /**
   * A downloaded transaction and, when it matched, what it matched.
   *
   * @param matchDate also set with a warning: the date of the entry it is about
   */
  public record Row(Transaction tx, LocalDate matchDate, String matchLabel, String warning) {}

  /** An entry the user made before the bank showed it, and the download that confirms it. */
  public record Confirmed(
      String banktivityAccount, BanktivityEntry entry, Transaction transaction) {}

  public static class AccountSection {
    private final String accountNumber;
    private final Mode mode;
    private final String banktivityAccount;
    private String error;
    private final List<Row> created = new ArrayList<>();
    private final List<Row> matched = new ArrayList<>();
    private final List<BanktivityEntry> unmatchedInBanktivity = new ArrayList<>();

    AccountSection(String accountNumber, Mode mode, String banktivityAccount) {
      this.accountNumber = accountNumber;
      this.mode = mode;
      this.banktivityAccount = banktivityAccount;
    }

    /**
     * @param suspectDate the date of the entry the warning is about, null without one
     */
    public void created(Transaction tx, LocalDate suspectDate, String warning) {
      created.add(new Row(tx, suspectDate, null, warning));
    }

    public void matched(Transaction tx, LocalDate matchDate, String matchLabel) {
      matched.add(new Row(tx, matchDate, matchLabel, null));
    }

    public void unmatchedInBanktivity(BanktivityEntry entry) {
      unmatchedInBanktivity.add(entry);
    }

    public void error(String error) {
      this.error = error;
    }

    public String getAccountNumber() {
      return accountNumber;
    }

    public String getBanktivityAccount() {
      return banktivityAccount;
    }

    public Mode getMode() {
      return mode;
    }

    public List<Row> getCreated() {
      return created;
    }

    public List<Row> getMatched() {
      return matched;
    }

    public List<BanktivityEntry> getUnmatchedInBanktivity() {
      return unmatchedInBanktivity;
    }

    public String getError() {
      return error;
    }
  }

  private final List<AccountSection> sections = new ArrayList<>();
  private final List<Confirmed> confirmed = new ArrayList<>();
  private final List<String> unsure = new ArrayList<>();

  public synchronized AccountSection section(
      String accountNumber, Mode mode, String banktivityAccount) {
    AccountSection section = new AccountSection(accountNumber, mode, banktivityAccount);
    sections.add(section);
    return section;
  }

  public List<AccountSection> getSections() {
    return sections;
  }

  /** Two statements of the same account can show the same transaction: the entry counts once. */
  public synchronized void confirmed(Confirmed match) {
    if (confirmed.stream().noneMatch(c -> c.entry().lineId() == match.entry().lineId())) {
      confirmed.add(match);
    }
  }

  /** The uncleared entries that can be marked as matched. */
  public List<Confirmed> getConfirmed() {
    return confirmed;
  }

  public synchronized void unsure(String entry) {
    unsure.add(entry);
  }

  /** The matched uncleared entries that aren't the only ones the download could be, as text. */
  public List<String> getUnsure() {
    return unsure;
  }

  /** The new transactions that may already be in Banktivity. */
  public List<Row> getSuspects() {
    return sections.stream()
        .flatMap(s -> s.getCreated().stream())
        .filter(r -> r.warning() != null)
        .filter(r -> !r.warning().endsWith(MATCHED_ELSEWHERE))
        .toList();
  }

  /** Why each new transaction may already be in Banktivity. By identity: two can be equal. */
  public Map<Transaction, String> possibleDuplicates() {
    Map<Transaction, String> warnings = new IdentityHashMap<>();
    getSuspects().forEach(r -> warnings.put(r.tx(), r.warning()));
    return warnings;
  }

  public String toMarkdown() {
    StringBuilder md = new StringBuilder();
    md.append("# Duplicate detection report\n\n");
    md.append("Generated ")
        .append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
        .append("\n\n");

    md.append("| Account | Mode | Downloaded | New | Matched | Warnings |\n");
    md.append("|---|---|---:|---:|---:|---:|\n");
    for (AccountSection s : sections) {
      long warnings = s.created.stream().filter(r -> r.warning() != null).count();
      md.append("| ")
          .append(s.accountNumber)
          .append(" | ")
          .append(modeLabel(s))
          .append(" | ")
          .append(s.created.size() + s.matched.size())
          .append(" | ")
          .append(s.created.size())
          .append(" | ")
          .append(s.matched.size())
          .append(" | ")
          .append(warnings)
          .append(" |\n");
    }

    for (AccountSection s : sections) {
      md.append("\n## ").append(s.accountNumber).append(" — ").append(modeLabel(s)).append("\n\n");
      switch (s.mode) {
        case BANKTIVITY_UNREADABLE ->
            md.append("Banktivity could not be read, so none of these is imported: ")
                .append(escape(s.error))
                .append("\n");
        case BANKTIVITY ->
            md.append("Matched transactions are already in Banktivity and aren't imported.\n");
      }

      if (!s.created.isEmpty()) {
        md.append("\n### ").append("New").append(" (").append(s.created.size()).append(")\n\n");
        md.append("| Date | Amount | Label | Warning |\n|---|---:|---|---|\n");
        for (Row r : s.created) {
          md.append("| ")
              .append(r.tx().getDate())
              .append(" | ")
              .append(r.tx().getAmount().toPlainString())
              .append(" | ")
              .append(escape(r.tx().getLabel()))
              .append(" | ")
              .append(r.warning() == null ? "" : "⚠ " + escape(r.warning()))
              .append(" |\n");
        }
      }

      if (!s.matched.isEmpty()) {
        md.append("\n### ")
            .append("Skipped: already in Banktivity")
            .append(" (")
            .append(s.matched.size())
            .append(")\n\n");
        md.append("| Date | Amount | Downloaded label | Matched date | Matched label |\n");
        md.append("|---|---:|---|---|---|\n");
        for (Row r : s.matched) {
          md.append("| ")
              .append(r.tx().getDate())
              .append(" | ")
              .append(r.tx().getAmount().toPlainString())
              .append(" | ")
              .append(escape(r.tx().getLabel()))
              .append(" | ")
              .append(r.matchDate())
              .append(" | ")
              .append(escape(r.matchLabel()))
              .append(" |\n");
        }
      }

      if (!s.unmatchedInBanktivity.isEmpty()) {
        md.append("\n### In Banktivity but not in this download (")
            .append(s.unmatchedInBanktivity.size())
            .append(")\n\n");
        md.append(
            "Not an error by itself (transfers entered from the other account, manual entries,"
                + " lines outside the download), but a line here that is the same as one under"
                + " *New* means a missed match.\n\n");
        md.append("| Date | Amount | Title | Bank description |\n|---|---:|---|---|\n");
        for (BanktivityEntry e : s.unmatchedInBanktivity) {
          md.append("| ")
              .append(e.date())
              .append(" | ")
              .append(e.amount().toPlainString())
              .append(" | ")
              .append(escape(e.title()))
              .append(" | ")
              .append(escape(e.rawDetails()))
              .append(" |\n");
        }
      }
    }
    return md.toString();
  }

  private static String modeLabel(AccountSection s) {
    return switch (s.mode) {
      case BANKTIVITY -> "Banktivity (" + s.banktivityAccount + ")";
      case BANKTIVITY_UNREADABLE -> "Banktivity (" + s.banktivityAccount + ") — UNREADABLE";
    };
  }

  private static String escape(String text) {
    if (text == null) return "";
    return text.replace("|", "\\|").replaceAll("\\s+", " ").trim();
  }
}
