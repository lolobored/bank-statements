package org.lolobored.banktivitysync.service.directimport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.Category;
import org.lolobored.banktivitysync.model.banktivity.NewTransaction;
import org.lolobored.banktivitysync.model.banktivity.StoredTransaction;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.banktivity.BanktivityWriter;
import org.lolobored.banktivitysync.service.banktivity.WriteGuard;
import org.lolobored.banktivitysync.service.rules.ImportPlan;
import org.lolobored.banktivitysync.service.rules.ImportSuggestion;
import org.lolobored.banktivitysync.service.rules.TransferPairer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Creates the transactions of an {@link ImportPlan} in Banktivity, after copying the vault.
 * Whatever isn't created is still missing in Banktivity, so the next run finds it again.
 */
@Service
public class DirectImporter {

  /** One refusal may be about one transaction, but several in a row are about something else. */
  private static final int MAX_FAILURES_IN_A_ROW = 3;

  private static final String CLI_SOURCE = "https://github.com/lolobored/banktivity-swift-mcp";

  /** How banktivity-cli says that Banktivity has been opened. */
  private static final String BLOCKED = "[write_blocked]";

  private final Logger logger = LoggerFactory.getLogger(DirectImporter.class);
  private final BanktivityService reader;
  private final BanktivityWriter writer;
  private final WriteGuard guard;

  public DirectImporter(BanktivityService reader, BanktivityWriter writer, WriteGuard guard) {
    this.reader = reader;
    this.writer = writer;
    this.guard = guard;
  }

  public static final class Result {
    private final List<String> toCheck = new ArrayList<>();
    private final List<String> failed = new ArrayList<>();
    private final Set<String> waitingAccounts = new HashSet<>();
    private int created;
    private int matched;
    private int waiting;
    private int alreadyThere;
    private String error;

    public int created() {
      return created;
    }

    /** How many entries of the user were marked as matched. */
    public int matched() {
      return matched;
    }

    /** Recent transfers left for a later run, as their other side isn't downloaded yet. */
    public int waiting() {
      return waiting;
    }

    /** The Banktivity accounts of these transfers. */
    public Set<String> waitingAccounts() {
      return waitingAccounts;
    }

    public int alreadyThere() {
      return alreadyThere;
    }

    /** The created transactions that weren't certain, each with the reason. */
    public List<String> toCheck() {
      return toCheck;
    }

    /** The transactions Banktivity refused, each with the reason. */
    public List<String> failed() {
      return failed;
    }

    /** Why the import stopped before the end, or null when it didn't. */
    public String error() {
      return error;
    }
  }

  /**
   * @param report what was done, for the user
   * @param finished false when it stopped before the end
   */
  public record Undo(List<String> report, boolean finished) {}

  /** A transaction to create, and why it should be checked. */
  private record Job(NewTransaction tx, List<String> reasons) {}

  /**
   * What would keep an import from writing, to find out before the banks are contacted.
   *
   * @param sitesWithPolicies those with a policy whose transactions may be created
   */
  public Optional<String> whyNotReady(Set<KnownSite> sitesWithPolicies) {
    if (writer.isOpen()) return Optional.of("Close Banktivity first, then run again");
    try {
      Path vault = writer.vault();
      try (Stream<Path> files = Files.list(vault)) {
        files.findFirst();
      }
      if (!writer.canImport()) {
        return Optional.of(
            "banktivity-cli can't import transactions: install the version from " + CLI_SOURCE);
      }
      boolean greatEastern = sitesWithPolicies.contains(KnownSite.GREAT_EASTERN);
      if (greatEastern && !writer.canImportIncome()) {
        return Optional.of(
            "banktivity-cli can't import dividends paid into another account: install the latest"
                + " version from "
                + CLI_SOURCE);
      }
      if (greatEastern && !writer.canImportFees()) {
        return Optional.of(
            "banktivity-cli can't import fees paid by selling units: install the latest version"
                + " from "
                + CLI_SOURCE);
      }
      if (sitesWithPolicies.contains(KnownSite.ROYAL_LONDON) && !writer.canImportReinvested()) {
        return Optional.of(
            "banktivity-cli can't import reinvested dividends: install the latest version from "
                + CLI_SOURCE);
      }
      return Optional.empty();
    } catch (BanktivityException e) {
      return Optional.of(e.getMessage());
    } catch (IOException e) {
      return Optional.of("Banktivity's vault can't be read, so it can't be copied: " + e);
    }
  }

  /**
   * @param dateTolerance by Banktivity account, the days duplicate detection accepts
   * @param warnings possible duplicates found by duplicate detection, by identity
   * @param directory where the copies of the vault and the lists for undoing go
   */
  public Result run(
      ImportPlan plan,
      Map<String, Integer> dateTolerance,
      Map<Transaction, String> warnings,
      Path directory,
      LocalDate today) {
    Result result = new Result();
    result.alreadyThere = plan.getAlreadyThere().size();
    ImportFolder folder = null;
    try {
      List<Job> jobs = jobs(plan, dateTolerance, warnings, today, result);
      List<ImportPlan.Match> matches = matches(plan);
      if (!jobs.isEmpty() || !matches.isEmpty()) {
        Path vault = writer.vault();
        folder = ImportFolder.create(directory, vault);
        logger.info("Copied Banktivity's vault to [{}]", folder);
        if (!jobs.isEmpty()) createAll(jobs, folder, result);
        for (ImportPlan.Match match : matches) match(match, folder, result);
      }
    } catch (BanktivityException | IOException | UncheckedIOException e) {
      result.error = e.getMessage() != null ? e.getMessage() : e.toString();
    }
    if (result.created == 0
        && result.matched == 0
        && (result.error == null || wroteNothing(result.error))) {
      discard(folder);
    } else {
      prune(directory);
    }
    return result;
  }

  private List<ImportPlan.Match> matches(ImportPlan plan) {
    if (plan.getMatches().isEmpty() || writer.canMatch()) return plan.getMatches();
    logger.warn(
        "{} entries the bank confirms stay uncleared: banktivity-cli can't mark them, install the"
            + " latest version from {}",
        plan.getMatches().size(),
        CLI_SOURCE);
    return List.of();
  }

  /** A refusal is about this entry alone. Any other failure ends the import. */
  private void match(ImportPlan.Match match, ImportFolder folder, Result result)
      throws IOException {
    Transaction tx = match.transaction();
    String entry =
        match.date()
            + " "
            + tx.getAmount().toPlainString()
            + " "
            + match.title()
            + " ("
            + match.account()
            + ")";
    try {
      guard.write(() -> {
        folder.recordMatch(
            new ImportFolder.Matched(
                match.lineId(), text(tx), match.title(), match.date().toString(), match.account()));
        writer.match(match.lineId(), tx.getAmount(), tx.getDate(), text(tx));
        return null;
      });
      result.matched++;
      logger.info("Marked as matched: {}", entry);
    } catch (BanktivityException e) {
      if (!e.getMessage().contains(BanktivityWriter.NOTHING_MATCHED)) throw e;
      folder.forgetLastMatch();
      result.failed.add(entry + ": " + e.getMessage());
    }
  }

  private static boolean wroteNothing(String error) {
    return error.equals(WriteGuard.INTERRUPTED)
        || error.contains(BanktivityWriter.NOTHING_IMPORTED)
        || error.contains(BLOCKED);
  }

  /**
   * Deletes what the last import created, except transactions whose amount, account or memo
   * changed, and gives the entries it marked as matched their former state. Refuses when it isn't
   * known what it created: deleting those of an earlier import instead would be wrong.
   */
  public Undo undoLast(Path directory) {
    List<String> report = new ArrayList<>();
    try {
      Optional<ImportFolder> last = ImportFolder.latestToUndo(directory);
      if (last.isEmpty()) {
        report.add("There is nothing to undo in " + directory);
        return new Undo(report, true);
      }
      if (last.get().isUnclear()) {
        report.add(
            "Nothing was deleted: the last import stopped without saying what it created. Check"
                + " Banktivity by hand. The copy of the vault made before it is in "
                + last.get()
                + ". Once checked, move this folder elsewhere, and --undo-import goes on with the"
                + " import before it");
        return new Undo(report, false);
      }
      List<ImportFolder.Created> created = last.get().created();
      ImportFolder copy = ImportFolder.create(directory, writer.vault());
      report.add("Undoing the import of " + last.get() + ", vault copied to " + copy);
      int deleted = 0;
      try {
        for (ImportFolder.Created c : created) {
          Optional<StoredTransaction> stored = writer.find(c.id());
          if (stored.isEmpty()) continue;
          if (!isUnchanged(c, stored.get())) {
            report.add("Transaction kept, it was changed since: " + c.id() + " " + c.title());
            continue;
          }
          guard.write(() -> {
            writer.delete(c.id());
            return null;
          });
          deleted++;
        }
        unmatch(last.get().matched(), report);
        last.get().markUndone();
      } finally {
        report.add("Transactions deleted: " + deleted + " of " + created.size());
      }
    } catch (BanktivityException | IOException | UncheckedIOException e) {
      report.add("Undo stopped, run it again to finish: " + e.getMessage());
      return new Undo(report, false);
    }
    return new Undo(report, true);
  }

  private void unmatch(List<ImportFolder.Matched> matched, List<String> report) throws IOException {
    if (matched.isEmpty()) return;
    int undone = 0;
    for (ImportFolder.Matched m : matched) {
      try {
        guard.write(() -> {
          writer.unmatch(m.lineId(), m.details());
          return null;
        });
        undone++;
      } catch (BanktivityException e) {
        if (!e.getMessage().contains(BanktivityWriter.NOTHING_UNMATCHED)) throw e;
        // never marked as the write failed, or undone before the last undo stopped
        if (e.getMessage().contains(BanktivityWriter.NOT_MATCHED)) continue;
        report.add("Entry left as it is: " + m.date() + " " + m.title() + ": " + e.getMessage());
      }
    }
    report.add("Entries no longer matched: " + undone + " of " + matched.size());
  }

  private List<Job> jobs(
      ImportPlan plan,
      Map<String, Integer> dateTolerance,
      Map<Transaction, String> warnings,
      LocalDate today,
      Result result) {
    List<Job> jobs = new ArrayList<>();
    List<Category> categories = null;
    for (var account : plan.getItemsByAccount().entrySet()) {
      for (ImportPlan.Item item : account.getValue()) {
        Transaction tx = item.transaction();
        ImportSuggestion s = item.suggestion();
        if (mayStillBePaired(plan, item, today)) {
          result.waiting++;
          result.waitingAccounts.add(account.getKey());
          continue;
        }
        List<String> reasons = new ArrayList<>(s.reviewReasons());
        if (warnings.get(tx) != null) reasons.add("maybe a duplicate: " + warnings.get(tx));
        Long categoryId = null;
        if (s.category() != null) {
          if (categories == null) categories = reader.categories();
          categoryId = categoryId(categories, s.category(), tx.getAmount());
          if (categoryId == null) {
            reasons.add("no category: not exactly one is named " + s.category());
          }
        }
        jobs.add(single(account.getKey(), tx, s.payee(), categoryId, reasons));
      }
    }
    for (ImportPlan.Ready r : plan.getReady()) {
      List<String> reasons = new ArrayList<>();
      if (warnings.get(r.transaction()) != null) {
        reasons.add("maybe a duplicate: " + warnings.get(r.transaction()));
      }
      NewTransaction tx = r.toCreate();
      if (r.category() != null) {
        if (categories == null) categories = reader.categories();
        Long id = categoryId(categories, r.category(), r.transaction().getAmount());
        if (id == null && tx.lines().stream().anyMatch(DirectImporter::needsCategory)) {
          // a sale has to be paid out to something, and a reinvested dividend to come from it
          result.failed.add(describe(tx) + ": not exactly one category is named " + r.category());
          continue;
        }
        if (id == null) reasons.add("no category: not exactly one is named " + r.category());
        tx = new NewTransaction(tx.date(), tx.title(), id, tx.lines());
      }
      jobs.add(new Job(tx, reasons));
    }
    for (ImportPlan.Transfer t : plan.getTransfers()) {
      LocalDate date = dateForBoth(t, dateTolerance);
      if (date == null) {
        List<String> reasons = List.of("transfer created as two transactions: the dates differ");
        jobs.add(single(t.fromAccount(), t.from(), t.payee(), null, reasons));
        jobs.add(single(t.toAccount(), t.to(), t.payee(), null, reasons));
        continue;
      }
      List<String> reasons = new ArrayList<>();
      for (Transaction side : List.of(t.from(), t.to())) {
        if (warnings.get(side) != null) reasons.add("maybe a duplicate: " + warnings.get(side));
      }
      jobs.add(
          new Job(
              new NewTransaction(
                  date,
                  title(t.payee(), t.from()),
                  null,
                  List.of(line(t.fromAccount(), t.from()), line(t.toAccount(), t.to()))),
              reasons));
    }
    return jobs;
  }

  private static boolean needsCategory(NewTransaction.Line line) {
    NewTransaction.Security security = line.security();
    return security != null && (security.paidOut() || security.reinvested());
  }

  /** All at once, which is fast. If one is refused, one by one, to create the others. */
  private void createAll(List<Job> jobs, ImportFolder folder, Result result) throws IOException {
    try {
      create(jobs, folder, result);
      return;
    } catch (BanktivityException e) {
      if (!nothingImported(e)) throw e;
      logger.info("Creating the transactions one by one, as one was refused");
    }
    int failuresInARow = 0;
    for (Job job : jobs) {
      try {
        create(List.of(job), folder, result);
        failuresInARow = 0;
      } catch (BanktivityException e) {
        if (!nothingImported(e)) throw e;
        result.failed.add(describe(job.tx()) + ": " + e.getMessage());
        if (++failuresInARow == MAX_FAILURES_IN_A_ROW) throw e;
      }
    }
  }

  /** One write: what it creates is recorded before the program may stop. */
  private void create(List<Job> jobs, ImportFolder folder, Result result) throws IOException {
    guard.write(() -> {
      createAndRecord(jobs, folder, result);
      return null;
    });
  }

  private void createAndRecord(List<Job> jobs, ImportFolder folder, Result result)
      throws IOException {
    List<Long> ids;
    folder.writing();
    try {
      ids = writer.importAll(jobs.stream().map(Job::tx).toList());
    } catch (BanktivityException e) {
      if (e.getMessage() != null && wroteNothing(e.getMessage())) folder.wroteNothing();
      throw e;
    }
    for (int i = 0; i < jobs.size(); i++) {
      Job job = jobs.get(i);
      result.created++;
      folder.record(ids.get(i), job.tx());
      if (!job.reasons().isEmpty()) {
        result.toCheck.add(describe(job.tx()) + ": " + String.join("; ", job.reasons()));
      }
    }
  }

  /** After any other failure, such as a timeout, trying again could create everything twice. */
  private static boolean nothingImported(BanktivityException e) {
    return e.getMessage().contains(BanktivityWriter.NOTHING_IMPORTED);
  }

  /**
   * A recent transfer whose other side may still come: the other bank may only show it tomorrow, or
   * failed in this run. Created alone, this side could no longer be paired.
   */
  private static boolean mayStillBePaired(ImportPlan plan, ImportPlan.Item item, LocalDate today) {
    Set<String> accounts = plan.accountsToPairWith();
    if (!item.suggestion().transfer() || accounts.size() < 2) return false;
    String other = item.suggestion().transferAccount();
    if (other != null && !accounts.contains(other)) return false;
    return !item.transaction().getDate().isBefore(today.minusDays(TransferPairer.MAX_DAYS_APART));
  }

  /**
   * One of the transfer's two dates, which duplicate detection accepts in both accounts. With any
   * other date, the next download would create a side again.
   */
  private static LocalDate dateForBoth(ImportPlan.Transfer t, Map<String, Integer> tolerance) {
    LocalDate from = t.from().getDate();
    LocalDate to = t.to().getDate();
    long apart = Math.abs(ChronoUnit.DAYS.between(from, to));
    if (apart <= tolerance.getOrDefault(t.toAccount(), 0)) return from;
    if (apart <= tolerance.getOrDefault(t.fromAccount(), 0)) return to;
    return null;
  }

  /** Two categories may share a name, such as rent paid and rent received. */
  private static Long categoryId(List<Category> categories, String name, BigDecimal amount) {
    List<Category> named = categories.stream().filter(c -> c.name().equals(name)).toList();
    if (named.size() > 1) {
      String type = amount.signum() < 0 ? "expense" : "income";
      named = named.stream().filter(c -> type.equals(c.type())).toList();
    }
    return named.size() == 1 ? named.get(0).id() : null;
  }

  private static Job single(
      String account, Transaction tx, String payee, Long categoryId, List<String> reasons) {
    return new Job(
        new NewTransaction(tx.getDate(), title(payee, tx), categoryId, List.of(line(account, tx))),
        reasons);
  }

  private static NewTransaction.Line line(String account, Transaction tx) {
    return new NewTransaction.Line(account, tx.getAmount(), text(tx));
  }

  private static String title(String payee, Transaction tx) {
    if (payee != null && !payee.isBlank()) return payee;
    String cleaned = text(tx).replaceAll("\\s+", " ").trim();
    return cleaned.isEmpty() ? "(no description)" : cleaned;
  }

  private static String text(Transaction tx) {
    return tx.getLabel() != null ? tx.getLabel() : "";
  }

  private static boolean isUnchanged(ImportFolder.Created created, StoredTransaction stored) {
    return created.lines().stream()
        .allMatch(c ->
            stored.lines().stream()
                .anyMatch(l ->
                    c.account().equals(l.account())
                        && c.amount().compareTo(l.amount()) == 0
                        && (l.memo() == null || l.memo().isBlank() || l.memo().equals(c.memo()))));
  }

  private static String describe(NewTransaction tx) {
    NewTransaction.Line line = tx.lines().get(0);
    return tx.date()
        + " "
        + line.amount().toPlainString()
        + " "
        + tx.title()
        + " ("
        + line.account()
        + ")";
  }

  private void discard(ImportFolder folder) {
    if (folder == null) return;
    try {
      folder.delete();
    } catch (IOException e) {
      logger.warn("Could not delete [{}]: {}", folder, e.getMessage());
    }
  }

  private void prune(Path directory) {
    try {
      ImportFolder.prune(directory);
    } catch (IOException e) {
      logger.warn("Could not delete old vault copies in [{}]: {}", directory, e.getMessage());
    }
  }
}
