package org.lolobored.bankstatements.service.directimport;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lolobored.bankstatements.model.Transaction;
import org.lolobored.bankstatements.model.banktivity.BanktivityLine;
import org.lolobored.bankstatements.model.banktivity.Category;
import org.lolobored.bankstatements.model.banktivity.NewTransaction;
import org.lolobored.bankstatements.model.banktivity.StoredTransaction;
import org.lolobored.bankstatements.service.banktivity.BanktivityException;
import org.lolobored.bankstatements.service.banktivity.BanktivityService;
import org.lolobored.bankstatements.service.banktivity.BanktivityWriter;
import org.lolobored.bankstatements.service.rules.ImportPlan;
import org.lolobored.bankstatements.service.rules.ImportSuggestion;

class DirectImporterTest {

  private static final String OCBC = "ocbc-savings";
  private static final String CARD = "ocbc-card";
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 30);

  /** Keeps transactions in memory, and can fail at the nth creation. */
  private static final class FakeVault implements BanktivityWriter {
    private final Path path;
    private final Map<Long, StoredTransaction> stored = new LinkedHashMap<>();
    private final Map<Long, NewTransaction> created = new LinkedHashMap<>();
    private final List<Long> tagged = new ArrayList<>();
    private int failAt = -1;
    private boolean failAfterWriting;
    private long nextId = 100;

    private FakeVault(Path path) {
      this.path = path;
    }

    @Override
    public Path vault() {
      return path;
    }

    @Override
    public long create(NewTransaction tx) {
      boolean fails = created.size() == failAt;
      if (fails && !failAfterWriting) throw new BanktivityException("Banktivity is open", null);
      long id = nextId++;
      created.put(id, tx);
      stored.put(id, new StoredTransaction(id, tx.date(), tx.title(), tx.lines()));
      if (fails) throw new BanktivityException("timed out", null);
      return id;
    }

    @Override
    public void tag(List<Long> ids, String tag) {
      assertThat(tag).isEqualTo("to-review");
      tagged.addAll(ids);
    }

    @Override
    public Optional<StoredTransaction> find(long id) {
      return Optional.ofNullable(stored.get(id));
    }

    @Override
    public void delete(long id) {
      stored.remove(id);
    }
  }

  @TempDir Path temp;
  private Path imports;
  private FakeVault vault;
  private DirectImporter importer;
  private final ImportPlan plan = new ImportPlan();
  private final Map<Transaction, String> warnings = new IdentityHashMap<>();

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
                              new Category(5, "Car", "Insurance:Car", "C2", "expense"));
                      case "lines" ->
                          vault.stored.values().stream()
                              .flatMap(t ->
                                  t.lines().stream()
                                      .filter(l -> l.account().equals(args[0]))
                                      .map(l ->
                                          new BanktivityLine(
                                              t.date(),
                                              l.amount(),
                                              t.title(),
                                              List.of(),
                                              l.memo())))
                              .toList();
                      default -> throw new UnsupportedOperationException(method.getName());
                    });
    importer = new DirectImporter(reader, vault);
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
  void createsWithPayeeCategoryAndBankTextThenTags() {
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
    assertThat(vault.tagged).containsExactly(100L);
    assertThat(result.isHandled(shop)).isTrue();
    assertThat(result.error()).isNull();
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
    assertThat(result.isHandled(shop)).isFalse();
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
    assertThat(result.isHandled(out)).isTrue();
    assertThat(result.isHandled(in)).isTrue();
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
    assertThat(result.isHandled(recent)).isTrue();
    assertThat(result.isHandled(old)).isTrue();
    assertThat(result.isHandled(elsewhere)).isTrue();
    assertThat(result.waiting()).isEqualTo(1);
  }

  @Test
  void sideAlreadyInBanktivityIsHandledWithoutCreatingIt() {
    Transaction late = tx(20, "500", "LATE");
    plan.addAlreadyThere(new ImportPlan.AlreadyThere(CARD, late, OCBC, TODAY));

    DirectImporter.Result result = run();

    assertThat(vault.created).isEmpty();
    assertThat(result.isHandled(late)).isTrue();
    assertThat(imports).doesNotExist();
  }

  @Test
  void whenNothingCanBeWrittenEverythingIsLeftForTheOfx() {
    Transaction shop = plan(CARD, tx(20, "-1", "SHOP"), "shop", "Groceries");
    Transaction waiting = transfer(OCBC, tx(29, "-500", "RECENT"), CARD);
    vault.failAt = 0;

    DirectImporter.Result result = run();

    assertThat(result.isHandled(shop)).isFalse();
    assertThat(result.isHandled(waiting)).isFalse();
    assertThat(result.error()).contains("Banktivity is open");
    assertThat(imports).isEmptyDirectory();
  }

  @Test
  void failureHalfwayLeavesOnlyTheRestForTheOfx() {
    Transaction first = plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    Transaction second = plan(CARD, tx(21, "-2", "B"), "b", "Groceries");
    Transaction third = plan(CARD, tx(22, "-3", "C"), "c", "Groceries");
    vault.failAt = 1;

    DirectImporter.Result result = run();

    assertThat(result.isHandled(first)).isTrue();
    assertThat(result.isHandled(second)).isFalse();
    assertThat(result.isHandled(third)).isFalse();
    assertThat(vault.tagged).containsExactly(100L);
  }

  @Test
  void transactionWrittenDespiteAnErrorIsNotLeftForTheOfx() {
    Transaction shop = plan(CARD, tx(20, "-1", "A"), "a", "Groceries");
    vault.failAt = 0;
    vault.failAfterWriting = true;

    assertThat(run().isHandled(shop)).isTrue();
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

    List<String> report = importer.undoLast(imports);

    assertThat(vault.stored).isEmpty();
    assertThat(report).anyMatch(r -> r.contains("2"));
    assertThat(importer.undoLast(imports)).anyMatch(r -> r.contains("nothing to undo"));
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

    List<String> report = importer.undoLast(imports);

    assertThat(vault.stored).containsKey(100L);
    assertThat(report).anyMatch(r -> r.contains("kept") && r.contains("100"));
  }

  @Test
  void keepsTheTenLatestCopies() throws Exception {
    for (int i = 0; i < 12; i++) {
      Files.createDirectories(imports.resolve("2026-11-%02d_100000".formatted(i + 1)));
    }
    Files.createDirectories(imports.resolve("my notes"));
    plan(CARD, tx(20, "-1", "A"), "a", "Groceries");

    run();

    try (Stream<Path> left = Files.list(imports)) {
      assertThat(left.map(p -> p.getFileName().toString()))
          .hasSize(11)
          .contains("my notes", "2026-11-12_100000")
          .doesNotContain("2026-11-03_100000");
    }
  }
}
