package org.lolobored.bankstatements.service.directimport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.lolobored.bankstatements.model.Transaction;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.NewTransaction;
import org.lolobored.bankstatements.model.banktivity.StoredTransaction;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.banktivity.BanktivityWriter;
import org.lolobored.bankstatements.service.rules.ImportPlan;
import org.lolobored.bankstatements.service.rules.ImportSuggestion;
import org.lolobored.bankstatements.service.rules.TransferPairer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Creates the transactions of an {@link ImportPlan} in Banktivity, after copying the vault. It
 * stops at the first failure: whatever isn't {@linkplain Result#isHandled handled} belongs in the
 * OFX, so a download is never lost.
 */
@Service
public class DirectImporter {

  private final Logger logger = LoggerFactory.getLogger(DirectImporter.class);
  private final BanktivityService reader;
  private final BanktivityWriter writer;

  public DirectImporter(BanktivityService reader, BanktivityWriter writer) {
    this.reader = reader;
    this.writer = writer;
  }

  public static final class Result {
    private final Set<Transaction> handled = Collections.newSetFromMap(new IdentityHashMap<>());
    private final List<String> toCheck = new ArrayList<>();
    private int created;
    private int waiting;
    private int alreadyThere;
    private String error;

    /** Whether the transaction is in Banktivity, or waits for the next run: not for the OFX. */
    public boolean isHandled(Transaction tx) {
      return handled.contains(tx);
    }

    public int created() {
      return created;
    }

    /** Recent transfers left for a later run, as their other side isn't downloaded yet. */
    public int waiting() {
      return waiting;
    }

    public int alreadyThere() {
      return alreadyThere;
    }

    /** The created transactions that weren't certain, each with the reason. */
    public List<String> toCheck() {
      return toCheck;
    }

    /** Why the import stopped, or null when it finished. */
    public String error() {
      return error;
    }
  }

  /** A transaction to create, and the downloaded ones it stands for. */
  private record Job(NewTransaction tx, List<Transaction> sources, List<String> reasons) {}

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
    List<Transaction> waiting = new ArrayList<>();
    ImportFolder folder = null;
    try {
      List<Job> jobs = jobs(plan, dateTolerance, warnings, today, waiting);
      if (!jobs.isEmpty()) {
        Path vault = writer.vault();
        folder = ImportFolder.create(directory, vault);
        logger.info("Copied Banktivity's vault to [{}]", folder);
        createAll(jobs, folder, result);
      }
    } catch (BanktivityException | IOException | UncheckedIOException e) {
      result.error = e.getMessage() != null ? e.getMessage() : e.toString();
    }
    if (result.error != null && result.created == 0) {
      // nothing written: the OFX takes everything, as without a direct import
      discard(folder);
      return result;
    }
    waiting.forEach(result.handled::add);
    result.waiting = waiting.size();
    plan.getAlreadyThere().forEach(a -> result.handled.add(a.transaction()));
    result.alreadyThere = plan.getAlreadyThere().size();
    if (folder != null) prune(directory);
    return result;
  }

  /**
   * Deletes what the last import created, except transactions whose amount or bank text changed.
   *
   * @return what was done, for the user
   */
  public List<String> undoLast(Path directory) {
    List<String> report = new ArrayList<>();
    try {
      Optional<ImportFolder> last = ImportFolder.latestToUndo(directory);
      if (last.isEmpty()) {
        report.add("There is nothing to undo in " + directory);
        return report;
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
          writer.delete(c.id());
          deleted++;
        }
        last.get().markUndone();
      } finally {
        report.add("Transactions deleted: " + deleted + " of " + created.size());
      }
    } catch (BanktivityException | IOException | UncheckedIOException e) {
      report.add("Undo stopped, run it again to finish: " + e.getMessage());
    }
    return report;
  }

  private List<Job> jobs(
      ImportPlan plan,
      Map<String, Integer> dateTolerance,
      Map<Transaction, String> warnings,
      LocalDate today,
      List<Transaction> waiting) {
    List<Job> jobs = new ArrayList<>();
    List<Category> categories = null;
    for (var account : plan.getItemsByAccount().entrySet()) {
      for (ImportPlan.Item item : account.getValue()) {
        Transaction tx = item.transaction();
        ImportSuggestion s = item.suggestion();
        if (mayStillBePaired(plan, item, today)) {
          waiting.add(tx);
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
              List.of(t.from(), t.to()),
              reasons));
    }
    return jobs;
  }

  private void createAll(List<Job> jobs, ImportFolder folder, Result result) throws IOException {
    List<Long> ids = new ArrayList<>();
    List<NewTransaction> done = new ArrayList<>();
    try {
      for (Job job : jobs) {
        try {
          long id = writer.create(job.tx());
          result.created++;
          done.add(job.tx());
          result.handled.addAll(job.sources());
          ids.add(id);
          folder.record(id, job.tx());
        } catch (BanktivityException e) {
          if (wasWritten(job.tx(), done)) {
            result.created++;
            result.handled.addAll(job.sources());
            result.toCheck.add(describe(job.tx()) + ": created, but an undo won't remove it");
          }
          throw e;
        }
        if (!job.reasons().isEmpty()) {
          result.toCheck.add(describe(job.tx()) + ": " + String.join("; ", job.reasons()));
        }
      }
    } finally {
      tag(ids);
    }
  }

  /**
   * After an error such as a timeout, whether the transaction is there all the same. If an equal
   * one was there before, this can be wrong, and the next run then finds the transaction missing.
   */
  private boolean wasWritten(NewTransaction tx, List<NewTransaction> done) {
    NewTransaction.Line line = tx.lines().get(0);
    try {
      long there =
          reader.lines(line.account(), tx.date()).stream()
              .filter(l -> l.date().equals(tx.date()))
              .filter(l -> l.amount().compareTo(line.amount()) == 0)
              .filter(l -> line.memo().equals(l.rawDetails()))
              .count();
      return there
          > done.stream()
              .filter(d -> d.date().equals(tx.date()) && d.lines().contains(line))
              .count();
    } catch (BanktivityException e) {
      return false;
    }
  }

  private void tag(List<Long> ids) {
    if (ids.isEmpty()) return;
    try {
      writer.tag(ids, ImportPlan.REVIEW_TAG);
    } catch (BanktivityException e) {
      logger.warn("Could not tag the new transactions: {}", e.getMessage());
    }
  }

  /** A recent transfer between downloaded accounts: the other bank may only show it tomorrow. */
  private static boolean mayStillBePaired(ImportPlan plan, ImportPlan.Item item, LocalDate today) {
    if (!item.suggestion().transfer() || plan.getItemsByAccount().size() < 2) return false;
    String other = item.suggestion().transferAccount();
    if (other != null && !plan.getItemsByAccount().containsKey(other)) return false;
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
        List.of(tx),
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
                        && c.memo().equals(l.memo() != null ? l.memo() : "")));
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
