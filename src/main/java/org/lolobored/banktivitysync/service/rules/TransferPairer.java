package org.lolobored.banktivitysync.service.rules;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;

/**
 * Finds the two sides of transfers between downloaded accounts in an {@link ImportPlan}, so each
 * would be created once, and the late sides of transfers Banktivity already has. Nearest dates are
 * matched first. When several matches are equally near, nothing is guessed: they are flagged.
 */
public final class TransferPairer {

  /** The two banks may date the same transfer this many days apart. */
  public static final int MAX_DAYS_APART = 3;

  /** A downloaded transaction still in the plan. Compared by identity. */
  private static final class Side {
    private final String account;
    private final ImportPlan.Item item;
    private final List<String> notes = new ArrayList<>();
    private boolean ambiguous;

    private Side(String account, ImportPlan.Item item) {
      this.account = account;
      this.item = item;
    }

    private Transaction tx() {
      return item.transaction();
    }

    private ImportSuggestion suggestion() {
      return item.suggestion();
    }
  }

  /** A line Banktivity already has in one of the plan's accounts. Compared by identity. */
  private static final class Existing {
    private final String account;
    private final BanktivityLine line;

    /** The real account on the other side; null when the line isn't a transfer. */
    private final String otherAccount;

    private Existing(String account, BanktivityLine line, String otherAccount) {
      this.account = account;
      this.line = line;
      this.otherAccount = otherAccount;
    }

    /** Entered from the other account: this account's bank text has never been seen. */
    private boolean awaitsItsBankLine() {
      return otherAccount != null && (line.rawDetails() == null || line.rawDetails().isBlank());
    }
  }

  /** A possible match; {@code other} is a {@link Side} or an {@link Existing}. */
  private record Match(Side side, Object other, long daysApart) {}

  private final ImportPlan plan;
  private final List<Side> sides = new ArrayList<>();
  private final List<Existing> existing = new ArrayList<>();
  private final Set<Object> settled = new HashSet<>();

  private TransferPairer(
      ImportPlan plan, Map<String, List<BanktivityLine>> existingLines, Set<String> realAccounts) {
    this.plan = plan;
    plan.getItemsByAccount()
        .forEach((account, items) -> items.forEach(i -> sides.add(new Side(account, i))));
    existingLines.forEach((account, lines) -> {
      for (BanktivityLine line : lines) {
        String other =
            line.otherAccounts().stream().filter(realAccounts::contains).findFirst().orElse(null);
        existing.add(new Existing(account, line, other));
      }
    });
  }

  /**
   * Moves paired transfers and late sides out of the plan's per-account items, and gives the
   * remaining ones the reasons to review them.
   *
   * @param existing Banktivity's lines around the plan's dates, by account
   * @param realAccounts every Banktivity account name, to tell transfers from categories
   */
  public static void pair(
      ImportPlan plan, Map<String, List<BanktivityLine>> existing, Set<String> realAccounts) {
    TransferPairer pairer = new TransferPairer(plan, existing, realAccounts);
    pairer.settleNearestFirst();
    pairer.explainTheRest();
    pairer.updateItems();
  }

  private void settleNearestFirst() {
    List<Match> matches = certainMatches();
    for (int days = 0; days <= MAX_DAYS_APART; days++) {
      List<Match> open = new ArrayList<>();
      Map<Object, Integer> choices = new HashMap<>();
      for (Match m : matches) {
        if (m.daysApart() != days || settled.contains(m.side()) || settled.contains(m.other())) {
          continue;
        }
        open.add(m);
        choices.merge(m.side(), 1, Integer::sum);
        choices.merge(m.other(), 1, Integer::sum);
      }
      for (Match m : open) {
        settled.add(m.side());
        settled.add(m.other());
        if (choices.get(m.side()) == 1 && choices.get(m.other()) == 1) {
          settle(m);
        } else {
          m.side().ambiguous = true;
          if (m.other() instanceof Side other) other.ambiguous = true;
        }
      }
    }
  }

  private List<Match> certainMatches() {
    List<Match> matches = new ArrayList<>();
    for (int i = 0; i < sides.size(); i++) {
      Side a = sides.get(i);
      for (Side b : sides.subList(i + 1, sides.size())) {
        if (couldBeTheSameTransfer(a, b) && looksLikeATransfer(a, b)) {
          matches.add(new Match(a, b, daysApart(a.tx().getDate(), b.tx().getDate())));
        }
      }
      if (!a.suggestion().transfer()) continue;
      for (Existing e : existing) {
        if (couldBeTheLateSideOf(a, e)) {
          matches.add(new Match(a, e, daysApart(a.tx().getDate(), e.line.date())));
        }
      }
    }
    return matches;
  }

  private void settle(Match m) {
    Side side = m.side();
    if (m.other() instanceof Existing e) {
      plan.addAlreadyThere(
          new ImportPlan.AlreadyThere(side.account, side.tx(), e.otherAccount, e.line.date()));
      return;
    }
    Side other = (Side) m.other();
    Side from = side.tx().getAmount().signum() < 0 ? side : other;
    Side to = from == side ? other : side;
    // the payee comes from the side that was recognised as a transfer
    Side named = from.suggestion().transfer() ? from : to;
    plan.addTransfer(
        new ImportPlan.Transfer(
            from.account, from.tx(), to.account, to.tx(), named.suggestion().payee()));
  }

  private void explainTheRest() {
    for (Side side : sides) {
      if (side.ambiguous) {
        side.notes.add("several possible other sides with this amount, not paired");
      } else if (settled.contains(side)) {
        continue;
      } else if (side.suggestion().transfer()) {
        side.notes.add(whyUnpaired(side));
        noteUncertainMatches(side);
      } else {
        noteUncertainMatches(side);
      }
    }
  }

  private String whyUnpaired(Side side) {
    for (Existing e : existing) {
      if (!e.account.equals(side.account)
          && sameCurrency(side.account, e.account)
          && isOpposite(side.tx().getAmount(), e.line.amount())
          && isNear(side.tx().getDate(), e.line.date())
          && !e.line.otherAccounts().contains(side.account)) {
        return "transfer: "
            + e.account
            + " already has "
            + e.line.amount().toPlainString()
            + " on "
            + e.line.date()
            + " not linked to "
            + side.account
            + ", creating this would count it twice";
      }
    }
    String other = otherAccount(side);
    if (other == null) return "transfer: other account unknown";
    return plan.getItemsByAccount().containsKey(other)
        ? "transfer: other side not found in " + other + ", not downloaded yet or another account"
        : "transfer: " + other + " isn't downloaded, so the other side can't be checked";
  }

  /** The suggested other account; null when history only knows the transaction's own account. */
  private static String otherAccount(Side side) {
    String other = side.suggestion().transferAccount();
    return side.account.equals(other) ? null : other;
  }

  private void noteUncertainMatches(Side side) {
    for (Side other : sides) {
      if (!settled.contains(other) && couldBeTheSameTransfer(side, other)) {
        side.notes.add(
            "maybe a transfer with "
                + other.account
                + ": opposite amount on "
                + other.tx().getDate());
        break;
      }
    }
    for (Existing e : existing) {
      if (!settled.contains(e) && couldBeTheLateSideOf(side, e)) {
        side.notes.add(
            "maybe already in Banktivity: transfer with "
                + e.otherAccount
                + " on "
                + e.line.date());
        break;
      }
    }
  }

  private void updateItems() {
    plan.getItemsByAccount().replaceAll((account, items) -> new ArrayList<>());
    for (Side side : sides) {
      if (settled.contains(side) && !side.ambiguous) continue;
      ImportSuggestion s = side.suggestion();
      List<String> reasons = new ArrayList<>(s.reviewReasons());
      reasons.addAll(side.notes);
      plan.add(
          side.account,
          side.tx(),
          new ImportSuggestion(
              s.payee(), s.category(), otherAccount(side), s.transfer(), s.source(), reasons));
    }
  }

  private boolean couldBeTheSameTransfer(Side a, Side b) {
    return !a.account.equals(b.account)
        && sameCurrency(a.account, b.account)
        && isOpposite(a.tx().getAmount(), b.tx().getAmount())
        && isNear(a.tx().getDate(), b.tx().getDate());
  }

  private static boolean looksLikeATransfer(Side a, Side b) {
    // the account in a suggestion is only the one history used most, so two transfers are enough
    return (a.suggestion().transfer() && b.suggestion().transfer())
        || b.account.equals(a.suggestion().transferAccount())
        || a.account.equals(b.suggestion().transferAccount());
  }

  private static boolean couldBeTheLateSideOf(Side side, Existing e) {
    return e.awaitsItsBankLine()
        && e.account.equals(side.account)
        && e.line.amount().compareTo(side.tx().getAmount()) == 0
        && isNear(side.tx().getDate(), e.line.date());
  }

  private boolean sameCurrency(String a, String b) {
    String currencyA = plan.currency(a);
    String currencyB = plan.currency(b);
    return currencyA == null || currencyB == null || currencyA.equalsIgnoreCase(currencyB);
  }

  private static boolean isOpposite(BigDecimal a, BigDecimal b) {
    return a.signum() != 0 && a.compareTo(b.negate()) == 0;
  }

  private static boolean isNear(LocalDate a, LocalDate b) {
    return daysApart(a, b) <= MAX_DAYS_APART;
  }

  private static long daysApart(LocalDate a, LocalDate b) {
    return Math.abs(ChronoUnit.DAYS.between(a, b));
  }
}
