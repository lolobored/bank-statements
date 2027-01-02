package org.lolobored.banktivitysync.service.directimport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

class DirectImporterTest {

  private static final String OCBC = "ocbc-savings";
  private static final String CARD = "ocbc-card";
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 30);

  /** Keeps transactions in memory, and can fail at the nth creation. */
  private static final class FakeVault implements BanktivityWriter {

    @Override
    public org.lolobored.banktivitysync.model.banktivity.ImportResult importPrices(
        String symbol, Map<LocalDate, BigDecimal> prices) {
      throw new UnsupportedOperationException();
    }

    private final Path path;
    private final Map<Long, StoredTransaction> stored = new LinkedHashMap<>();
    private final Map<Long, NewTransaction> created = new LinkedHashMap<>();
    private final Map<String, String> refusals = new LinkedHashMap<>();
    private final List<Integer> calls = new ArrayList<>();
    private boolean canImport = true;
    private boolean canImportIncome = true;
    private boolean canImportFees = true;
    private boolean canImportReinvested = true;
    private boolean open;
    private long nextId = 100;
    private Runnable duringImport = () -> {};
    private Runnable afterWrite = () -> {};

    private FakeVault(Path path) {
      this.path = path;
    }

    @Override
    public boolean isOpen() {
      return open;
    }

    @Override
    public Path vault() {
      return path;
    }

    @Override
    public boolean canImport() {
      return canImport;
    }

    @Override
    public boolean canImportIncome() {
      return canImportIncome;
    }

    @Override
    public boolean canImportFees() {
      return canImportFees;
    }

    @Override
    public boolean canImportReinvested() {
      return canImportReinvested;
    }

    @Override
    public List<Long> importAll(List<NewTransaction> txs) {
      calls.add(txs.size());
      duringImport.run();
      for (NewTransaction tx : txs) {
        String refusal = refusals.get(tx.title());
        if (refusal != null) throw new BanktivityException(refusal, null);
      }
      List<Long> ids = new ArrayList<>();
      for (NewTransaction tx : txs) {
        long id = nextId++;
        created.put(id, tx);
        // the bank's description is in the import record: the memo stays empty
        List<NewTransaction.Line> lines =
            tx.lines().stream()
                .map(l -> new NewTransaction.Line(l.account(), l.amount(), null))
                .toList();
        stored.put(id, new StoredTransaction(id, tx.date(), tx.title(), lines));
        ids.add(id);
      }
      afterWrite.run();
      return ids;
    }

    private final Map<Long, String> matched = new LinkedHashMap<>();
    private final Map<Long, String> matchFailures = new LinkedHashMap<>();
    private boolean canMatch = true;
    private boolean matchThenFail;
    private final Map<Long, String> unmatchFailures = new LinkedHashMap<>();

    @Override
    public boolean canMatch() {
      return canMatch;
    }

    @Override
    public void match(long lineId, BigDecimal amount, LocalDate date, String details) {
      String failure = matchFailures.get(lineId);
      if (failure != null) throw new BanktivityException(failure, null);
      matched.put(lineId, amount + " " + date + " " + details);
      if (matchThenFail) throw new BanktivityException("timed out after 600s", null);
    }

    @Override
    public void unmatch(long lineId, String details) {
      String failure = unmatchFailures.get(lineId);
      if (failure != null) throw new BanktivityException(failure, null);
      if (matched.get(lineId) == null || !matched.get(lineId).endsWith(details)) {
        throw new BanktivityException("Nothing was unmatched: " + NOT_MATCHED, null);
      }
      matched.remove(lineId);
    }

    @Override
    public Optional<StoredTransaction> find(long id) {
      return Optional.ofNullable(stored.get(id));
    }

    @Override
    public void delete(long id) {
      stored.remove(id);
      afterWrite.run();
    }
  }

  @TempDir Path temp;
  private Path imports;
  private FakeVault vault;
  private DirectImporter importer;
  private final ImportPlan plan = new ImportPlan();
  private final Map<Transaction, String> warnings = new IdentityHashMap<>();
  private final WriteGuard guard = new WriteGuard();

  @BeforeEach
  void setUp() throws Exception {
    imports = temp.resolve("imports");
    Path bank8 = Files.createDirectories(temp.resolve("Test.bank8/StoreContent"));
    Files.writeString(bank8.resolve("core.sql"), "original");
    vault = new FakeVault(temp.resolve("Test.bank8"));
    BanktivityService reader =
        (BanktivityService)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {BanktivityService.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "categories" ->
                          List.of(
                              new Category(1, "Groceries", "Food:Groceries", "G", "expense"),
                              new Category(2, "Rent", "Home:Rent", "R1", "expense"),
                              new Category(3, "Rent", "Income:Rent", "R2", "income"),
                              new Category(4, "Car", "Car", "C1", "expense"),
                              new Category(5, "Car", "Insurance:Car", "C2", "expense"),
                              new Category(6, "Investment Income", "Income:Fund", "I", "income"));
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
    importer = new DirectImporter(reader, vault, guard);
    plan.account(OCBC, "SGD");
    plan.account(CARD, "SGD");
  }

  private static Transaction tx(int day, String amount, String label) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2026, 12, day));
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel(label);
    return tx;
  }

  private Transaction plan(String account, Transaction tx, String payee, String category) {
    plan.add(account, tx, new ImportSuggestion(payee, category, null, false, "rule", List.of()));
    return tx;
  }

  private Transaction transfer(String account, Transaction tx, String other) {
    plan.add(account, tx, new ImportSuggestion("transfer", null, other, true, "rule", List.of()));
    return tx;
  }

  private DirectImporter.Result run() {
    return importer.run(plan, Map.of(OCBC, 5, CARD, 0), warnings, imports, TODAY);
  }

  private Path onlyRun() throws Exception {
    try (Stream<Path> runs = Files.list(imports)) {
      return runs.toList().get(0);
    }
  }

  @Test
  void createsWithPayeeCategoryAndBankText() {
    Transaction shop = plan(CARD, tx(20, "-12.34", "SHOP  1\nSINGAPORE"), "shop", "Groceries");

    DirectImporter.Result result = run();

    assertThat(vault.created.values())
        .containsExactly(
            new NewTransaction(
                shop.getDate(),
                "shop",
                1L,
                List.of(
                    new NewTransaction.Line(
                        CARD, new BigDecimal("-12.34"), "SHOP  1\nSINGAPORE"))));
    assertThat(result.error()).isNull();
  }

  @Test
  void createsAndUndoesInvestmentEntries() {
    Transaction fee = tx(20, "-1.50", "REF5 Redemption Fee");
    NewTransaction toCreate =
        new NewTransaction(
            fee.getDate(),
            "Redemption Fee",
            null,
            List.of(new NewTransaction.Line("funds", fee.getAmount(), fee.getLabel())));
    plan.addReady(new ImportPlan.Ready("funds", fee, toCreate, "Groceries"));
    Transaction sold = tx(21, "1045", "REF2 SELL");
    var security =
        new NewTransaction.Security(
            "EXMPL", new BigDecimal("100"), new BigDecimal("10.5"), new BigDecimal("5"));
    NewTransaction sale =
        new NewTransaction(
            sold.getDate(),
            "Sell EXMPL",
            null,
            List.of(new NewTransaction.Line("funds", sold.getAmount(), sold.getLabel(), security)));
    plan.addReady(new ImportPlan.Ready("funds", sold, sale, null));

    assertThat(run().created()).isEqualTo(2);
    assertThat(vault.created.values())
        .containsExactly(
            new NewTransaction(fee.getDate(), "Redemption Fee", 1L, toCreate.lines()), sale);

    importer.undoLast(imports);
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void createsAndUndoesADividendPaidIntoAnotherAccount() {
    Transaction credit = tx(20, "50.25", "GIRO 0123456789 GREAT EASTERN LIFE");
    var fund = new NewTransaction.Security("glsif", null, null, null, new BigDecimal("50.25"));
    NewTransaction toCreate =
        new NewTransaction(
            credit.getDate(),
            "Dividend glsif",
            null,
            List.of(
                new NewTransaction.Line(OCBC, credit.getAmount(), credit.getLabel()),
                new NewTransaction.Line("life insurance", BigDecimal.ZERO, null, fund)));
    plan.addReady(new ImportPlan.Ready(OCBC, credit, toCreate, "Investment Income"));

    assertThat(run().toCheck()).isEmpty();
    assertThat(vault.created.values())
        .containsExactly(
            new NewTransaction(credit.getDate(), "Dividend glsif", 6L, toCreate.lines()));

    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void importsEverythingAtOnce() throws Exception {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");

    assertThat(run().created()).isEqualTo(2);

    assertThat(vault.calls).containsExactly(2);
    assertThat(Files.readAllLines(onlyRun().resolve("created.jsonl"))).hasSize(2);
  }

  @Test
  void copiesTheVaultBeforeWriting() throws Exception {
    plan(CARD, tx(20, "-12.34", "SHOP"), "shop", "Groceries");

    run();

    assertThat(onlyRun().resolve("Test.bank8/StoreContent/core.sql")).hasContent("original");
  }

  @Test
  void writesNothingWhenTheVaultCannotBeCopied() throws Exception {
    Transaction shop = plan(CARD, tx(20, "-12.34", "SHOP"), "shop", "Groceries");
    Files.writeString(imports, "a file, not a folder");

    DirectImporter.Result result = run();

    assertThat(vault.created).isEmpty();
    assertThat(result.error()).isNotNull();
  }

  @Test
  void sameCategoryNameIsChosenByIncomeOrExpenseElseLeftEmpty() {
    plan(OCBC, tx(18, "-900", "RENT PAID"), "landlord", "Rent");
    plan(OCBC, tx(18, "800", "RENT RECEIVED"), "tenant", "Rent");
    plan(OCBC, tx(18, "-50", "CAR THING"), "garage", "Car");

    DirectImporter.Result result = run();

    assertThat(vault.created.values())
        .extracting(NewTransaction::categoryId)
        .containsExactly(2L, 3L, null);
    assertThat(result.toCheck()).anyMatch(c -> c.contains("garage") && c.contains("Car"));
  }

  @Test
  void emptyPayeeGetsTheBankText() {
    plan(OCBC, tx(18, "-9", "SOME\n  TEXT"), "", null);

    run();

    assertThat(vault.created.values())
        .extracting(NewTransaction::title)
        .containsExactly("SOME TEXT");
  }

  @Test
  void transferIsOneTransactionOnTheDateBothAccountsAccept() {
    // the card only matches exact dates: any other date would be created again next time
    Transaction out = tx(20, "-300", "CARD PAYMENT");
    Transaction in = tx(22, "300", "PAYMENT RECEIVED");
    plan.addTransfer(new ImportPlan.Transfer(OCBC, out, CARD, in, "transfer"));

    DirectImporter.Result result = run();

    assertThat(vault.created.values())
        .containsExactly(
            new NewTransaction(
                in.getDate(),
                "transfer",
                null,
                List.of(
                    new NewTransaction.Line(OCBC, new BigDecimal("-300"), "CARD PAYMENT"),
                    new NewTransaction.Line(CARD, new BigDecimal("300"), "PAYMENT RECEIVED"))));
  }

  @Test
  void transferWithNoDateBothAcceptIsCreatedAsTwo() {
    plan.addTransfer(
        new ImportPlan.Transfer(
            OCBC, tx(20, "-300", "OUT"), CARD, tx(22, "300", "IN"), "transfer"));

    importer.run(plan, Map.of(OCBC, 0, CARD, 0), warnings, imports, TODAY);

    assertThat(vault.created.values()).hasSize(2).allMatch(t -> t.lines().size() == 1);
  }

  @Test
  void recentTransferWaitsForItsOtherSideThenIsCreatedAlone() {
    Transaction recent = transfer(OCBC, tx(28, "-500", "RECENT"), CARD);
    Transaction old = transfer(OCBC, tx(20, "-500", "OLD"), CARD);
    Transaction elsewhere = transfer(OCBC, tx(29, "-70", "ELSEWHERE"), "broker");

    DirectImporter.Result result = run();

    assertThat(vault.created.values())
        .extracting(t -> t.lines().get(0).memo())
        .containsExactly("OLD", "ELSEWHERE");
    assertThat(result.waiting()).isEqualTo(1);
  }

  @Test
  void recentTransferWaitsWhenTheOtherBankFailed() {
    // only one account was downloaded: created alone, this side could no longer be paired
    ImportPlan oneBank = new ImportPlan();
    oneBank.account(OCBC, "SGD");
    oneBank.notDownloaded("uob-joint");
    for (String other : new String[] {"uob-joint", null}) {
      oneBank.add(
          OCBC,
          tx(29, "-250", "TO " + other),
          new ImportSuggestion("transfer", null, other, true, "rule", List.of()));
    }

    DirectImporter.Result result = importer.run(oneBank, Map.of(OCBC, 5), warnings, imports, TODAY);

    assertThat(vault.created).isEmpty();
    assertThat(result.waiting()).isEqualTo(2);
  }

  @Test
  void sideAlreadyInBanktivityIsNotCreated() {
    Transaction late = tx(20, "500", "LATE");
    plan.addAlreadyThere(new ImportPlan.AlreadyThere(CARD, late, OCBC, TODAY));

    assertThat(run().alreadyThere()).isEqualTo(1);

    assertThat(vault.created).isEmpty();
    assertThat(imports).doesNotExist();
  }

  @Test
  void refusedTransactionDoesNotStopTheOthers() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    plan(CARD, tx(22, "-3", "C"), "c", "Groceries");
    vault.refusals.put("b", "[invalid_input] Nothing was imported, because of b");

    DirectImporter.Result result = run();

    assertThat(result.created()).isEqualTo(2);
    assertThat(result.failed())
        .singleElement()
        .asString()
        .contains("-2 b")
        .contains("[invalid_input] Nothing was imported, because of b");
    assertThat(result.error()).isNull();
  }

  @Test
  void stopsAtOnceWhenItIsUnclearWhetherSomethingWasCreated() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    // trying again could create everything twice
    vault.refusals.put("b", "timed out");

    DirectImporter.Result result = run();

    assertThat(vault.calls).containsExactly(2);
    assertThat(result.created()).isZero();
    assertThat(result.error()).contains("timed out");
  }

  @Test
  void keepsTheCopyWhenItIsUnclearWhetherSomethingWasCreated() throws Exception {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    vault.refusals.put("a", "timed out");

    run();

    assertThat(onlyRun().resolve("Test.bank8/StoreContent/core.sql")).hasContent("original");
  }

  @Test
  void dropsTheUselessCopyWhenNothingWasCreated() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    vault.refusals.put("a", "[invalid_input] Nothing was imported");

    assertThat(run().failed()).hasSize(1);

    assertThat(imports).isEmptyDirectory();
  }

  @Test
  void interruptedBeforeTheFirstWriteWritesNothingAndKeepsNoCopy() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    guard.stop();

    DirectImporter.Result result = run();

    assertThat(vault.calls).isEmpty();
    assertThat(result.error()).contains("interrupted");
    assertThat(imports).isEmptyDirectory();
  }

  @Test
  void interruptedBetweenTwoWritesKeepsWhatWasCreatedForUndo() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    plan(CARD, tx(22, "-3", "C"), "c", "Groceries");
    // refused all at once, so they are created one by one
    vault.refusals.put("b", "[invalid_input] Nothing was imported, because of b");
    vault.afterWrite = this::beginShutdown;

    DirectImporter.Result result = run();

    assertThat(vault.calls).containsExactly(3, 1);
    assertThat(result.created()).isEqualTo(1);
    assertThat(result.error()).contains("interrupted");
    // another run undoes it
    new DirectImporter(null, vault, new WriteGuard()).undoLast(imports);
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void aShutdownDuringTheWriteLeavesItRecordedAndStartsNoOther() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    plan(CARD, tx(22, "-3", "C"), "c", "Groceries");
    vault.refusals.put("c", "[invalid_input] Nothing was imported, because of c");
    // the first write that creates something is the first of the one by one
    vault.duringImport =
        () -> {
          if (vault.calls.size() == 2) beginShutdown();
        };

    DirectImporter.Result result = run();

    assertThat(vault.calls).containsExactly(3, 1);
    assertThat(result.created()).isEqualTo(1);
    assertThat(result.error()).contains("interrupted");
    // another run undoes it
    new DirectImporter(null, vault, new WriteGuard()).undoLast(imports);
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void anInterruptedUndoStopsAndCanBeRunAgain() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    run();
    vault.afterWrite = this::beginShutdown;

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(vault.stored).hasSize(1);
    assertThat(undo.finished()).isFalse();
    assertThat(undo.report())
        .anyMatch(r -> r.contains("run it again") && r.contains("interrupted"));

    vault.afterWrite = () -> {};
    new DirectImporter(null, vault, new WriteGuard()).undoLast(imports);
    assertThat(vault.stored).isEmpty();
  }

  /** As the shutdown hook does, on its own thread: it waits for the write in progress. */
  private void beginShutdown() {
    new Thread(guard::stop).start();
    while (!guard.isClosing()) Thread.onSpinWait();
  }

  @Test
  void readyOnlyWhenBanktivityIsClosedAndTheVaultIsThere() throws Exception {
    assertThat(importer.whyNotReady(Set.of())).isEmpty();

    vault.open = true;
    assertThat(importer.whyNotReady(Set.of())).get().asString().contains("Close Banktivity");

    vault.open = false;
    Files.delete(temp.resolve("Test.bank8/StoreContent/core.sql"));
    Files.delete(temp.resolve("Test.bank8/StoreContent"));
    Files.delete(temp.resolve("Test.bank8"));
    assertThat(importer.whyNotReady(Set.of())).get().asString().contains("Test.bank8");
  }

  @Test
  void notReadyWithoutTheImportCommand() {
    vault.canImport = false;

    assertThat(importer.whyNotReady(Set.of())).get().asString().contains("banktivity-cli");
  }

  @Test
  void onlyARunWithDividendsNeedsTheirSupport() {
    assertThat(importer.whyNotReady(Set.of(KnownSite.GREAT_EASTERN))).isEmpty();

    vault.canImportIncome = false;

    assertThat(importer.whyNotReady(Set.of(KnownSite.GREAT_EASTERN)))
        .get()
        .asString()
        .contains("banktivity-cli can't import dividends paid into another account");
    assertThat(importer.whyNotReady(Set.of())).isEmpty();
  }

  @Test
  void onlyARunWithPoliciesNeedsTheSupportForFees() {
    vault.canImportFees = false;

    assertThat(importer.whyNotReady(Set.of(KnownSite.GREAT_EASTERN)))
        .get()
        .asString()
        .contains("banktivity-cli can't import fees paid by selling units");
    assertThat(importer.whyNotReady(Set.of())).isEmpty();
  }

  @Test
  void aFeeWithoutItsCategoryFailsAloneWithoutBeingTried() {
    Transaction fee = tx(14, "-50.00", "Policy Fee");
    var security =
        NewTransaction.Security.paidOut("EXIN", new BigDecimal("40"), new BigDecimal("1.25"));
    var line = new NewTransaction.Line("policy", fee.getAmount(), "Policy Fee", security);
    plan.addReady(
        new ImportPlan.Ready(
            "policy",
            fee,
            new NewTransaction(fee.getDate(), "Policy fee EXIN", null, List.of(line)),
            "Unknown"));
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");

    DirectImporter.Result result = run();

    assertThat(result.created()).isEqualTo(1);
    assertThat(result.failed())
        .singleElement()
        .asString()
        .contains("Policy fee EXIN", "not exactly one category is named Unknown");
    assertThat(vault.calls).containsExactly(1);
  }

  @Test
  void possibleDuplicateIsListedToCheck() {
    Transaction shop = plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    warnings.put(shop, "same amount in Banktivity on 2026-12-19");

    assertThat(run().toCheck()).anyMatch(c -> c.contains("same amount in Banktivity"));
  }

  @Test
  void undoDeletesTheLastImportOnlyOnce() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    run();

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(vault.stored).isEmpty();
    assertThat(undo.report()).anyMatch(r -> r.contains("2"));
    assertThat(undo.finished()).isTrue();
    DirectImporter.Undo again = importer.undoLast(imports);
    assertThat(again.report()).anyMatch(r -> r.contains("nothing to undo"));
    assertThat(again.finished()).isTrue();
  }

  /** A good import, whose folder sorts before those of the test. */
  private Path anEarlierImport() throws Exception {
    plan(CARD, tx(19, "-7", "GOOD"), "good", "Groceries");
    assertThat(run().created()).isEqualTo(1);
    Path earlier = imports.resolve("2026-12-01_100000");
    Files.move(onlyRun(), earlier);
    return earlier;
  }

  /** The next run, which has one transaction of its own. */
  private DirectImporter.Result nextRun(DirectImporter by) {
    ImportPlan next = new ImportPlan();
    next.account(CARD, "SGD");
    next.add(
        CARD,
        tx(20, "-1", "A"),
        new ImportSuggestion("a", "Groceries", null, false, "rule", List.of()));
    return by.run(next, Map.of(CARD, 0), warnings, imports, TODAY);
  }

  private boolean latestIsUnclear() {
    try {
      return ImportFolder.latestToUndo(imports).orElseThrow().isUnclear();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private Path newestFolder() throws Exception {
    try (Stream<Path> runs = Files.list(imports)) {
      return runs.max(Comparator.naturalOrder()).orElseThrow();
    }
  }

  @Test
  void anImportThatEndedUnclearIsNotSkippedByTheUndo() throws Exception {
    Path earlier = anEarlierImport();
    vault.refusals.put("a", "timed out");
    assertThat(nextRun(importer).error()).contains("timed out");
    Path unclear = newestFolder();
    assertThat(unclear).isNotEqualTo(earlier);

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(undo.finished()).isFalse();
    assertThat(undo.report())
        .singleElement()
        .asString()
        .contains(unclear.toString(), "Check Banktivity by hand", "Nothing was deleted");
    assertThat(vault.stored).hasSize(1);
    assertThat(earlier.resolve("created.jsonl")).exists();

    // once checked and moved away, the one before can be undone
    Files.move(unclear, temp.resolve("checked"));
    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void anImportKilledWhileWritingIsNotSkippedByTheUndo() throws Exception {
    anEarlierImport();
    vault.afterWrite =
        () -> {
          throw new AssertionError("killed");
        };
    assertThatThrownBy(() -> nextRun(importer)).hasMessage("killed");

    assertThat(importer.undoLast(imports).finished()).isFalse();
    assertThat(vault.stored).hasSize(2);
  }

  @Test
  void aCopyInterruptedBeforeAnyWriteDoesNotBlockTheUndo() throws Exception {
    anEarlierImport();
    Files.createDirectories(imports.resolve("2026-12-02_100000/Test.bank8/StoreContent"));

    assertThat(importer.undoLast(imports).finished()).isTrue();

    assertThat(vault.stored).isEmpty();
  }

  @Test
  void aWriteKnownToHaveCreatedNothingDoesNotBlockTheUndo() throws Exception {
    Path earlier = anEarlierImport();
    // as when its folder can't be deleted
    ImportFolder refused = ImportFolder.create(imports, temp.resolve("Test.bank8"));
    refused.writing();
    assertThat(ImportFolder.latestToUndo(imports)).get().hasToString(refused.toString());

    refused.wroteNothing();

    assertThat(ImportFolder.latestToUndo(imports)).get().hasToString(earlier.toString());
  }

  @Test
  void aRefusedWriteIsNoUnclearOne() throws Exception {
    List<Boolean> unclear = new ArrayList<>();
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    vault.refusals.put("a", "[invalid_input] Nothing was imported, because of a");
    vault.refusals.put("b", "[invalid_input] Nothing was imported, because of b");
    // the second transaction is the third write
    vault.duringImport = () -> unclear.add(latestIsUnclear());

    run();

    assertThat(unclear).containsExactly(true, true, true);
    assertThat(imports).isEmptyDirectory();
  }

  @Test
  void anUndoneImportDoesNotHideAnEarlierOne() throws Exception {
    anEarlierImport();
    nextRun(importer);

    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).hasSize(1);
    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void undoKeepsATransactionThatNowHoldsSomethingElse() {
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    run();
    vault.stored.put(
        100L,
        new StoredTransaction(
            100,
            LocalDate.of(2026, 12, 20),
            "a",
            List.of(new NewTransaction.Line(CARD, new BigDecimal("-9"), "A"))));

    List<String> report = importer.undoLast(imports).report();

    assertThat(vault.stored).containsKey(100L);
    assertThat(report).anyMatch(r -> r.contains("kept") && r.contains("100"));
  }

  @Test
  void keepsTheThreeLatestCopies() throws Exception {
    for (int i = 0; i < 12; i++) {
      Files.createDirectories(imports.resolve("2026-11-%02d_100000".formatted(i + 1)));
    }
    Files.createDirectories(imports.resolve("my notes"));
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");

    run();

    try (Stream<Path> left = Files.list(imports)) {
      assertThat(left.map(p -> p.getFileName().toString()))
          .hasSize(4)
          .contains("my notes", "2026-11-12_100000", "2026-11-11_100000")
          .doesNotContain("2026-11-10_100000");
    }
  }

  private void planFee() {
    Transaction fee = tx(14, "-50.00", "Policy Fee");
    var security =
        NewTransaction.Security.paidOut("EXIN", new BigDecimal("40"), new BigDecimal("1.25"));
    plan.addReady(
        new ImportPlan.Ready(
            "policy",
            fee,
            new NewTransaction(
                fee.getDate(),
                "Policy fee EXIN",
                null,
                List.of(
                    new NewTransaction.Line("policy", fee.getAmount(), "Policy Fee", security))),
            "Rent"));
  }

  @Test
  void createsAndUndoesAFeePaidBySellingUnits() {
    planFee();

    assertThat(run().created()).isEqualTo(1);
    // the expense, although an income has the same name
    assertThat(vault.created.values())
        .singleElement()
        .extracting(NewTransaction::categoryId)
        .isEqualTo(2L);

    // as Banktivity returns it
    NewTransaction created = vault.created.get(100L);
    vault.stored.put(
        100L,
        new StoredTransaction(
            100L,
            created.date(),
            created.title(),
            List.of(
                new NewTransaction.Line("policy", new BigDecimal("-50.00"), null),
                new NewTransaction.Line("Rent", new BigDecimal("50.00"), null))));
    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void undoesAnImportOfAVersionWithoutFees() throws Exception {
    planFee();
    run();
    Path created = onlyRun().resolve("created.jsonl");
    String line = Files.readString(created);
    assertThat(line).contains(",\"paidOut\":true");
    Files.writeString(created, line.replace(",\"paidOut\":true", ""));

    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  private void planReinvested(String category) {
    Transaction dividend = tx(14, "30.00", "Regular AMC");
    var security =
        NewTransaction.Security.reinvested("EXGR", new BigDecimal("25"), new BigDecimal("1.2"));
    var line = new NewTransaction.Line("pension", dividend.getAmount(), "Regular AMC", security);
    plan.addReady(
        new ImportPlan.Ready(
            "pension",
            dividend,
            new NewTransaction(dividend.getDate(), "Dividend EXGR", null, List.of(line)),
            category));
  }

  @Test
  void aReinvestedDividendWithoutItsCategoryFailsAloneWithoutBeingTried() {
    planReinvested("Unknown");
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");

    DirectImporter.Result result = run();

    assertThat(result.created()).isEqualTo(1);
    assertThat(result.failed())
        .singleElement()
        .asString()
        .contains("Dividend EXGR", "not exactly one category is named Unknown");
    assertThat(vault.calls).containsExactly(1);
  }

  @Test
  void createsAndUndoesAReinvestedDividend() throws Exception {
    planReinvested("Rent");

    assertThat(run().created()).isEqualTo(1);
    // the income, although an expense has the same name
    assertThat(vault.created.get(100L).categoryId()).isNotNull().isNotEqualTo(2L);

    // as Banktivity returns it
    NewTransaction created = vault.created.get(100L);
    vault.stored.put(
        100L,
        new StoredTransaction(
            100L,
            created.date(),
            created.title(),
            List.of(
                new NewTransaction.Line("pension", new BigDecimal("30.00"), null),
                new NewTransaction.Line("Rent", new BigDecimal("-30.00"), null))));
    // a version without them wrote no such mark
    Path file = onlyRun().resolve("created.jsonl");
    String line = Files.readString(file);
    assertThat(line).contains(",\"reinvested\":true");
    Files.writeString(file, line.replace(",\"reinvested\":true", ""));

    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.stored).isEmpty();
  }

  @Test
  void eachSiteNeedsTheSupportForItsOwnPolicies() {
    vault.canImportReinvested = false;
    assertThat(importer.whyNotReady(Set.of(KnownSite.GREAT_EASTERN))).isEmpty();
    assertThat(importer.whyNotReady(Set.of(KnownSite.GREAT_EASTERN, KnownSite.ROYAL_LONDON)))
        .get()
        .asString()
        .contains("banktivity-cli can't import reinvested dividends");

    vault.canImportReinvested = true;
    vault.canImportIncome = false;
    vault.canImportFees = false;
    assertThat(importer.whyNotReady(Set.of(KnownSite.ROYAL_LONDON))).isEmpty();
  }

  // --- entries the bank confirms ---

  private ImportPlan.Match confirmed(long lineId) {
    Transaction download = tx(23, "-50.00", "ECH LOAN " + lineId);
    ImportPlan.Match match =
        new ImportPlan.Match(OCBC, lineId, LocalDate.of(2026, 12, 24), "loan", download);
    plan.addMatch(match);
    return match;
  }

  @Test
  void marksAnEntryAndUndoesIt() throws Exception {
    confirmed(7);

    DirectImporter.Result result = run();

    assertThat(vault.matched).containsEntry(7L, "-50.00 2026-12-23 ECH LOAN 7");
    assertThat(result.created()).isZero();
    assertThat(result.matched()).isEqualTo(1);
    assertThat(result.error()).isNull();
    assertThat(onlyRun().resolve("Test.bank8/StoreContent/core.sql")).exists();

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(undo.finished()).isTrue();
    assertThat(undo.report()).contains("Entries no longer matched: 1 of 1");
    assertThat(vault.matched).isEmpty();
    assertThat(importer.undoLast(imports).report())
        .singleElement()
        .asString()
        .contains("nothing to undo");
  }

  @Test
  void createsAndMarksInOneImport() {
    plan(CARD, tx(20, "-12.34", "SHOP"), "shop", null);
    confirmed(7);

    DirectImporter.Result result = run();

    assertThat(result.created()).isEqualTo(1);
    assertThat(result.matched()).isEqualTo(1);
    importer.undoLast(imports);
    assertThat(vault.stored).isEmpty();
    assertThat(vault.matched).isEmpty();
  }

  @Test
  void aRefusedEntryDoesNotStopTheOthers() {
    vault.matchFailures.put(
        7L, "Nothing was matched, because of line item 7: It is in a statement");
    confirmed(7);
    confirmed(8);

    DirectImporter.Result result = run();

    assertThat(result.matched()).isEqualTo(1);
    assertThat(result.failed()).singleElement().asString().contains("loan", "in a statement");
    assertThat(result.error()).isNull();
    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.matched).isEmpty();
  }

  @Test
  void onlyRefusedEntriesLeaveNoImport() throws Exception {
    vault.matchFailures.put(
        7L, "Nothing was matched, because of line item 7: It is in a statement");
    confirmed(7);

    run();

    assertThat(importer.undoLast(imports).report().get(0)).contains("nothing to undo");
  }

  @Test
  void anEntryWhoseWriteTimedOutCanBeUndone() {
    vault.matchThenFail = true;
    confirmed(7);

    DirectImporter.Result result = run();

    assertThat(result.error()).contains("timed out");
    assertThat(vault.matched).containsKey(7L);
    importer.undoLast(imports);
    assertThat(vault.matched).isEmpty();
  }

  @Test
  void anEntryThatCannotBeUnmatchedIsReported() {
    confirmed(7);
    run();
    vault.unmatchFailures.put(
        7L, "Nothing was unmatched, because of line item 7: It is in a statement");

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(undo.finished()).isTrue();
    assertThat(undo.report()).anyMatch(l -> l.contains("loan") && l.contains("in a statement"));
    assertThat(undo.report()).contains("Entries no longer matched: 0 of 1");
  }

  @Test
  void anOlderCliLeavesTheEntriesAlone() {
    vault.canMatch = false;
    confirmed(7);

    DirectImporter.Result result = run();

    assertThat(vault.matched).isEmpty();
    assertThat(result.matched()).isZero();
    assertThat(result.error()).isNull();
    assertThat(result.failed()).isEmpty();
  }

  @Test
  void aRefusedEntryIsNotPartOfTheUndo() {
    vault.matchFailures.put(
        7L, "Nothing was matched, because of line item 7: It is in a statement");
    confirmed(7);
    confirmed(8);
    run();
    vault.unmatchFailures.put(
        7L, "Nothing was unmatched, because of line item 7: It is in a statement");

    DirectImporter.Undo undo = importer.undoLast(imports);

    assertThat(undo.report()).contains("Entries no longer matched: 1 of 1");
    assertThat(undo.report()).noneMatch(l -> l.contains("in a statement"));
  }

  @Test
  void anUndoThatStoppedCanBeRunAgain() {
    confirmed(7);
    confirmed(8);
    run();
    vault.unmatchFailures.put(8L, "timed out after 600s");
    assertThat(importer.undoLast(imports).finished()).isFalse();
    assertThat(vault.matched).containsOnlyKeys(8L);

    vault.unmatchFailures.clear();

    assertThat(importer.undoLast(imports).finished()).isTrue();
    assertThat(vault.matched).isEmpty();
  }

  @Test
  void nothingIsMarkedOnceTheRunIsInterrupted() {
    guard.stop();
    confirmed(7);

    assertThat(run().error()).isEqualTo(WriteGuard.INTERRUPTED);

    assertThat(vault.matched).isEmpty();
    assertThat(importer.undoLast(imports).report().get(0)).contains("nothing to undo");
  }
}
