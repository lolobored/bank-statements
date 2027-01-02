package org.lolobored.banktivitysync.service.dedup.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.dedup.DedupReport;

class TransactionDeduplicationServiceImplTest {

  private TransactionDeduplicationServiceImpl service;
  private FakeBanktivity banktivity;

  @BeforeEach
  void setUp() {
    banktivity = new FakeBanktivity();
    service = new TransactionDeduplicationServiceImpl(banktivity);
  }

  // --- unit tests for the matching logic ---

  @Test
  void exactMatchIsNearDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "-50.00", "UBER EATS");
    var historical = historical("2026-01-01", "-50.00", "uber eats");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isTrue();
  }

  @Test
  void anInvestmentEntryNeedsTheSameReferenceTypeAndDate() {
    LocalDate day = LocalDate.of(2027, 1, 15);
    Transaction tx = tx(day, "7.00", "REF1 Dividends");
    tx.setInvestment(
        new org.lolobored.banktivitysync.service.investment.InvestmentEntry.Dividend(
            "REF1", day, tx.getAmount(), "EXMPL"));
    BigDecimal amount = new BigDecimal("7.0");

    assertThat(
            service.isNearDuplicate(
                tx, new BanktivityEntry(day, amount, "x", "REF1 Dividends"), 5, 0.85))
        .isTrue();
    assertThat(
            service.isNearDuplicate(
                tx, new BanktivityEntry(day, amount, "x", "REF2 Dividends"), 5, 0.85))
        .isFalse();
    assertThat(
            service.isNearDuplicate(
                tx, new BanktivityEntry(day.plusDays(1), amount, "x", "REF1 Dividends"), 5, 0.85))
        .isFalse();
    // entered by hand, so without a reference
    assertThat(
            service.isNearDuplicate(
                tx, new BanktivityEntry(day.plusDays(5), amount, "x", null), 5, 0.85))
        .isTrue();
    assertThat(
            service.isNearDuplicate(
                tx, new BanktivityEntry(day.plusDays(6), amount, "x", null), 5, 0.85))
        .isFalse();
  }

  @Test
  void differentAmountIsNotDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "-50.00", "UBER EATS");
    var historical = historical("2026-01-01", "-49.00", "uber eats");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isFalse();
  }

  @Test
  void dateWithinToleranceIsNearDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 4), "-50.00", "UBER EATS");
    var historical = historical("2026-01-01", "-50.00", "uber eats");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isTrue();
  }

  @Test
  void dateBeyondToleranceIsNotDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 7), "-50.00", "UBER EATS");
    var historical = historical("2026-01-01", "-50.00", "uber eats");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isFalse();
  }

  @Test
  void descriptionSubstringIsNearDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "-50.00", "UBER EATS SINGAPORE PTE LTD");
    var historical = historical("2026-01-01", "-50.00", "uber eats");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isTrue();
  }

  @Test
  void similarDescriptionIsNearDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "-50.00", "STARBUCKS COFFEE");
    var historical = historical("2026-01-01", "-50.00", "starbucks coffe");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isTrue();
  }

  @Test
  void differentDescriptionIsNotDuplicate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "-50.00", "STARBUCKS");
    var historical = historical("2026-01-01", "-50.00", "mcdonalds");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isFalse();
  }

  // --- which transactions are left ---

  /** The dates left, newest first as banks deliver them, when Banktivity has these lines. */
  private List<LocalDate> left(Map<String, Account> settings, Transaction... downloaded) {
    return service
        .dropKnown(List.of(statement("ACC1", downloaded)), settings, new DedupReport())
        .get(0)
        .getTransactions()
        .stream()
        .map(Transaction::getDate)
        .toList();
  }

  private static BanktivityEntry imported(LocalDate date, String amount, String bankText) {
    return new BanktivityEntry(date, new BigDecimal(amount), "renamed", bankText);
  }

  @Test
  void perAccountDateToleranceIsRespected() {
    banktivity.entries = List.of(imported(LocalDate.of(2026, 1, 1), "-50.00", "MERCHANT"));
    Transaction shifted = tx(LocalDate.of(2026, 1, 4), "-50.00", "MERCHANT");
    Map<String, Account> settings = withBanktivity("ACC1", "ocbc");

    assertThat(left(settings, shifted)).isEmpty();
    settings.get("ACC1").setDateTolerance(0);
    assertThat(left(settings, shifted)).containsExactly(shifted.getDate());
  }

  @Test
  void eachOfSeveralIdenticalTransactionsNeedsItsOwnLine() {
    LocalDate day = LocalDate.of(2026, 5, 5);
    banktivity.entries =
        List.of(
            imported(day, "-6.90", "KOPI KING"),
            imported(day, "-6.90", "KOPI KING"),
            imported(day.plusDays(1), "-6.90", "KOPI KING"));

    assertThat(
            left(
                withBanktivity("ACC1", "ocbc"),
                tx(day.plusDays(2), "-6.90", "KOPI KING"),
                tx(day.plusDays(1), "-6.90", "KOPI KING"),
                tx(day, "-6.90", "KOPI KING"),
                tx(day, "-6.90", "KOPI KING")))
        .containsExactly(day.plusDays(2));
  }

  @Test
  void exactDateIsNotTakenByANewerNeighbour() {
    banktivity.entries = List.of(imported(LocalDate.of(2026, 5, 13), "-15.90", "BAKERY"));

    assertThat(
            left(
                withBanktivity("ACC1", "ocbc"),
                tx(LocalDate.of(2026, 5, 14), "-15.90", "BAKERY"),
                tx(LocalDate.of(2026, 5, 13), "-15.90", "BAKERY")))
        .containsExactly(LocalDate.of(2026, 5, 14));
  }

  @Test
  void closestDateWinsWhenNoneIsExact() {
    banktivity.entries = List.of(imported(LocalDate.of(2026, 1, 1), "-50.00", "MERCHANT"));

    assertThat(
            left(
                withBanktivity("ACC1", "ocbc"),
                tx(LocalDate.of(2026, 1, 4), "-50.00", "MERCHANT PTE LTD"),
                tx(LocalDate.of(2026, 1, 3), "-50.00", "MERCHANT PTE LTD")))
        .containsExactly(LocalDate.of(2026, 1, 4));
  }

  // --- normalisation ---

  @Test
  void emptyLabelMatchesOnAmountAndDate() {
    Transaction tx = tx(LocalDate.of(2026, 1, 1), "50.70", "");
    assertThat(
            service.isNearDuplicate(tx, historical("2026-01-01", "50.70", "cash rebate"), 5, 0.85))
        .isTrue();
    assertThat(
            service.isNearDuplicate(tx, historical("2026-01-01", "50.71", "cash rebate"), 5, 0.85))
        .isFalse();
    assertThat(
            service.isNearDuplicate(tx, historical("2026-01-09", "50.70", "cash rebate"), 5, 0.85))
        .isFalse();
  }

  @Test
  void reorderedWordsAreNearDuplicate() {
    // OCBC moved the reference number between two downloads
    Transaction tx = tx(LocalDate.of(2026, 12, 21), "-500.00", "to John Doe OTHR-Other 9876543210");
    var historical = historical("2026-12-21", "-500.00", "othr other 9876543210 to john doe");
    assertThat(service.isNearDuplicate(tx, historical, 5, 0.85)).isTrue();
  }

  @Test
  void matchesLineWithoutDescription() {
    // OCBC card cash rebates come without a description; Banktivity shows the renamed title
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 11, 30), new BigDecimal("50.70"), "cash rebate", null));
    Statement stmt = statement("ACC1", tx(LocalDate.of(2026, 11, 30), "50.7", ""));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions()).isEmpty();
  }

  @Test
  void labelledEntryIsPreferredOverEmptyOne() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "", null),
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "coffee", "KOPI KING"));
    Statement stmt = statement("ACC1", tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"));
    DedupReport report = new DedupReport();

    service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), report);

    assertThat(report.getSections().get(0).getMatched())
        .singleElement()
        .satisfies(r -> assertThat(r.matchLabel()).isEqualTo("KOPI KING"));
  }

  @Test
  void dropsTransactionsAlreadyInBanktivity() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 2), new BigDecimal("-50.00"), "uber", "UBER EATS SINGAPORE"));
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 1, 3), "-50.00", "UBER EATS"),
            tx(LocalDate.of(2026, 1, 3), "-12.00", "STARBUCKS"));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions())
        .extracting(Transaction::getLabel)
        .containsExactly("STARBUCKS");
  }

  @Test
  void asksForAWindowWideEnoughToWarnAndForDownloadedAmounts() {
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 1, 20), "-50.00", "UBER EATS"),
            tx(LocalDate.of(2026, 1, 10), "-12.00", "STARBUCKS"));

    service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(banktivity.accountName).isEqualTo("ocbc");
    assertThat(banktivity.from).isEqualTo(LocalDate.of(2025, 12, 31));
    assertThat(banktivity.to).isEqualTo(LocalDate.of(2026, 1, 30));
    assertThat(banktivity.amounts)
        .containsExactlyInAnyOrder(new BigDecimal("-50.00"), new BigDecimal("-12.00"));
  }

  @Test
  void fallsBackToTitleForManualEntries() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-12.00"), "Starbucks", null));
    Statement stmt = statement("ACC1", tx(LocalDate.of(2026, 1, 3), "-12.00", "STARBUCKS 123"));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions()).isEmpty();
  }

  @Test
  void matchesEachEntryOnlyOnce() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "coffee", "KOPI KING"));
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"),
            tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions()).hasSize(1);
  }

  @Test
  void keepsSimilarSameDayEntriesApart() {
    // OCBC posts two bonus lines with the same amount and day and similar labels; the one that
    // re-downloads unchanged must not steal the twin of the one whose date and label shifted.
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 12, 9), new BigDecimal("47.42"), "bonus", "360 INVEST BONUS"),
            new BanktivityEntry(
                LocalDate.of(2026, 12, 9), new BigDecimal("47.42"), "bonus", "360 SALARY BONUS"));
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 12, 11), "47.42", "360 INVEST B"),
            tx(LocalDate.of(2026, 12, 9), "47.42", "360 SALARY BONUS"));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions()).isEmpty();
  }

  @Test
  void keepsEverythingWhenBanktivityCannotBeRead() {
    banktivity.failure = new BanktivityException("banktivity-cli not found");
    Statement stmt = statement("ACC1", tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"));

    List<Statement> result =
        service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), new DedupReport());

    assertThat(result.get(0).getTransactions()).hasSize(1);
  }

  // --- dedup report ---

  @Test
  void reportRecordsBanktivityDecisions() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "coffee", "KOPI KING"),
            new BanktivityEntry(
                LocalDate.of(2026, 1, 12), new BigDecimal("-12.00"), "Grab", "GRAB RIDES"),
            new BanktivityEntry(
                LocalDate.of(2026, 1, 4), new BigDecimal("-99.00"), "transfer", null));
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"),
            tx(LocalDate.of(2026, 1, 4), "-12.00", "STARBUCKS"));
    DedupReport report = new DedupReport();

    service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), report);

    DedupReport.AccountSection section = report.getSections().get(0);
    assertThat(section.getMode()).isEqualTo(DedupReport.Mode.BANKTIVITY);
    assertThat(section.getMatched())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.tx().getLabel()).isEqualTo("KOPI KING");
          assertThat(r.matchDate()).isEqualTo(LocalDate.of(2026, 1, 3));
          assertThat(r.matchLabel()).isEqualTo("KOPI KING");
        });
    assertThat(section.getCreated())
        .singleElement()
        .satisfies(r -> {
          assertThat(r.tx().getLabel()).isEqualTo("STARBUCKS");
          assertThat(r.warning()).contains("2026-01-12").contains("GRAB RIDES");
          assertThat(r.matchDate()).isEqualTo(LocalDate.of(2026, 1, 12));
        });
    // -12.00 Grab on the 12th is outside the ±5 day match window of the download (3rd–4th)
    assertThat(section.getUnmatchedInBanktivity())
        .extracting(BanktivityEntry::title)
        .containsExactly("transfer");
  }

  @Test
  void reportFlagsSuspectAlreadyMatchedToAnotherTransaction() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "coffee", "KOPI KING"));
    Statement stmt =
        statement(
            "ACC1",
            tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"),
            tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI KING"));
    DedupReport report = new DedupReport();

    service.dropKnown(List.of(stmt), withBanktivity("ACC1", "ocbc"), report);

    assertThat(report.getSections().get(0).getCreated())
        .singleElement()
        .satisfies(r -> assertThat(r.warning()).contains("matched to another"));
  }

  @Test
  void unreadableAccountIsReportedAndKeepsItsTransactions() {
    banktivity.failure = new BanktivityException("Account not found: ocbc");
    DedupReport report = new DedupReport();

    service.dropKnown(
        List.of(statement("ACC1", tx(LocalDate.of(2026, 1, 1), "-9.00", "KOPI"))),
        withBanktivity("ACC1", "ocbc"),
        report);

    DedupReport.AccountSection section = report.getSections().get(0);
    assertThat(section.getMode()).isEqualTo(DedupReport.Mode.BANKTIVITY_UNREADABLE);
    assertThat(section.getError()).contains("Account not found");
    assertThat(section.getCreated()).hasSize(1);
  }

  @Test
  void reportRendersMarkdown() {
    banktivity.entries =
        List.of(
            new BanktivityEntry(
                LocalDate.of(2026, 1, 3), new BigDecimal("-5.00"), "coffee", "KOPI | KING"));
    DedupReport report = new DedupReport();
    service.dropKnown(
        List.of(
            statement(
                "ACC1",
                tx(LocalDate.of(2026, 1, 3), "-5.00", "KOPI | KING"),
                tx(LocalDate.of(2026, 1, 3), "-8.00", "NEW SHOP"))),
        withBanktivity("ACC1", "ocbc"),
        report);

    String md = report.toMarkdown();

    assertThat(md)
        .contains("| ACC1 | Banktivity (ocbc) | 2 | 1 | 1 | 0 |")
        .contains("### New (1)")
        .contains("| 2026-01-03 | -8.00 | NEW SHOP |")
        .contains("### Skipped: already in Banktivity (1)")
        .contains("KOPI \\| KING");
  }

  @Test
  void normalizesLabel() {
    assertThat(service.normalize("  UBER  EATS!! ")).isEqualTo("uber eats");
    assertThat(service.normalize(null)).isEqualTo("");
    assertThat(service.normalize("Starbucks #42")).isEqualTo("starbucks 42");
  }

  // --- helpers ---

  private Map<String, Account> withBanktivity(String accountNumber, String banktivityAccount) {
    Account account = new Account();
    account.setBanktivityAccount(banktivityAccount);
    Map<String, Account> map = new HashMap<>();
    map.put(accountNumber, account);
    return map;
  }

  private static class FakeBanktivity implements BanktivityService {

    @Override
    public List<BanktivityTrade> trades(String accountName, LocalDate from) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.Security> securities() {
      throw new UnsupportedOperationException();
    }

    @Override
    public java.util.Optional<org.lolobored.banktivitysync.model.banktivity.StoredPrice>
        latestPrice(String symbol, LocalDate date) {
      throw new UnsupportedOperationException();
    }

    List<BanktivityEntry> entries = List.of();
    BanktivityException failure;
    String accountName;
    LocalDate from;
    LocalDate to;
    Set<BigDecimal> amounts;

    @Override
    public void configure(String cliPath, String vaultPath) {}

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.BanktivityLine> lines(
        String accountName, LocalDate from) {
      return List.of();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.ImportRule> importRules() {
      return List.of();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.TransactionTemplate> templates() {
      return List.of();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.Category> categories() {
      return List.of();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.ScheduledTransaction>
        scheduledTransactions() {
      throw new UnsupportedOperationException();
    }

    @Override
    public org.lolobored.banktivitysync.model.banktivity.InvestmentPosition position(String name) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Set<String> accountNames() {
      return Set.of();
    }

    @Override
    public List<BanktivityEntry> findEntries(
        String accountName, LocalDate from, LocalDate to, Set<BigDecimal> amountsOfInterest) {
      this.accountName = accountName;
      this.from = from;
      this.to = to;
      this.amounts = amountsOfInterest;
      if (failure != null) throw failure;
      return entries;
    }
  }

  private Transaction tx(LocalDate date, String amount, String label) {
    Transaction tx = new Transaction();
    tx.setDate(date);
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel(label);
    tx.setType(Transaction.DEBIT_TYPE);
    return tx;
  }

  private static BanktivityEntry historical(String date, String amount, String label) {
    return new BanktivityEntry(LocalDate.parse(date), new BigDecimal(amount), label, null);
  }

  private Statement statement(String accountNumber, Transaction... txs) {
    Statement stmt = new Statement();
    stmt.setAccountNumber(accountNumber);
    stmt.setCurrency("SGD");
    stmt.setAccountType(Statement.DEBIT_ACCOUNT);
    for (Transaction tx : txs) stmt.addTransaction(tx);
    return stmt;
  }
}
