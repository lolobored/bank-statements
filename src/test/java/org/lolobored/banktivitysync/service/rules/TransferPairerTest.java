package org.lolobored.banktivitysync.service.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.banktivity.BanktivityLine;

class TransferPairerTest {

  private static final String OCBC = "ocbc-savings";
  private static final String UOB = "uob-checking";
  private static final Set<String> REAL_ACCOUNTS = Set.of(OCBC, UOB, "broker");

  private final ImportPlan plan = new ImportPlan();
  private final Map<String, List<BanktivityLine>> existing = new HashMap<>();

  TransferPairerTest() {
    plan.account(OCBC, "SGD");
    plan.account(UOB, "SGD");
  }

  private static ImportSuggestion transferTo(String account) {
    return new ImportSuggestion("transfer", null, account, true, "rule → template 3", List.of());
  }

  private static ImportSuggestion category(String payee, String category) {
    return new ImportSuggestion(payee, category, null, false, "rule → template 4", List.of());
  }

  private void download(
      String account, int day, String amount, String label, ImportSuggestion suggestion) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2026, 12, day));
    tx.setAmount(new BigDecimal(amount));
    tx.setLabel(label);
    plan.add(account, tx, suggestion);
  }

  private void inBanktivity(String account, int day, String amount, String other, String raw) {
    existing
        .computeIfAbsent(account, a -> new ArrayList<>())
        .add(
            new BanktivityLine(
                LocalDate.of(2026, 12, day),
                new BigDecimal(amount),
                "transfer",
                List.of(other),
                raw));
  }

  private void pair() {
    TransferPairer.pair(plan, existing, REAL_ACCOUNTS);
  }

  private List<ImportPlan.Item> items(String account) {
    return plan.getItemsByAccount().get(account);
  }

  @Test
  void bothSidesBecomeOneConfidentTransferKeepingBothBankTexts() {
    download(UOB, 21, "500.00", "Inward Credit-FAST", transferTo(OCBC));
    download(OCBC, 21, "-500.0", "OTHR-Other 123", transferTo(UOB));

    pair();

    assertThat(items(OCBC)).isEmpty();
    assertThat(items(UOB)).isEmpty();
    assertThat(plan.getTransfers()).hasSize(1);
    ImportPlan.Transfer t = plan.getTransfers().get(0);
    assertThat(t.fromAccount()).isEqualTo(OCBC);
    assertThat(t.toAccount()).isEqualTo(UOB);
    assertThat(t.payee()).isEqualTo("transfer");
    assertThat(t.from().getLabel()).isEqualTo("OTHR-Other 123");
    assertThat(t.to().getLabel()).isEqualTo("Inward Credit-FAST");
  }

  @Test
  void oneSideNamingTheOtherAccountIsEnough() {
    download(OCBC, 21, "11.11", "OTHR ride via PayNow", category("ride", "Taxi"));
    download(UOB, 21, "-11.11", "PAYNOW-FAST OTHR ride", transferTo(OCBC));

    pair();

    assertThat(plan.getTransfers()).hasSize(1);
    assertThat(plan.getTransfers().get(0).payee()).isEqualTo("transfer");
  }

  @Test
  void sameAmountWithoutAnyTransferIsNotPairedButFlagged() {
    download(OCBC, 13, "22.22", "BISTRO REFUND", category("bistro", "Bar/Restaurant"));
    download(UOB, 13, "-22.22", "BURGER PLACE", category("burger", "Bar/Restaurant"));

    pair();

    assertThat(plan.getTransfers()).isEmpty();
    assertThat(items(OCBC).get(0).suggestion().reviewReasons())
        .anyMatch(r -> r.startsWith("maybe a transfer with uob-checking"));
    assertThat(items(OCBC).get(0).suggestion().category()).isEqualTo("Bar/Restaurant");
  }

  @Test
  void nearestDateWinsAndDatesTooFarApartAreNotPaired() {
    download(OCBC, 20, "-500", "first", transferTo(UOB));
    download(OCBC, 22, "-500", "second", transferTo(UOB));
    download(UOB, 22, "500", "in", transferTo(OCBC));

    pair();

    assertThat(plan.getTransfers()).hasSize(1);
    assertThat(plan.getTransfers().get(0).from().getLabel()).isEqualTo("second");
    assertThat(items(OCBC)).hasSize(1);

    ImportPlan far = new ImportPlan();
    far.account(OCBC, "SGD");
    far.account(UOB, "SGD");
    far.add(OCBC, plan.getTransfers().get(0).from(), transferTo(UOB));
    Transaction late = new Transaction();
    late.setDate(LocalDate.of(2026, 12, 26));
    late.setAmount(new BigDecimal("500"));
    late.setLabel("late");
    far.add(UOB, late, transferTo(OCBC));
    TransferPairer.pair(far, Map.of(), REAL_ACCOUNTS);
    assertThat(far.getTransfers()).isEmpty();
  }

  @Test
  void severalPossibleMatchesAreFlaggedNotGuessed() {
    download(OCBC, 21, "-500", "same", transferTo(UOB));
    download(OCBC, 21, "-500", "same", transferTo(UOB));
    download(UOB, 21, "500", "in", transferTo(OCBC));

    pair();

    assertThat(plan.getTransfers()).isEmpty();
    assertThat(items(OCBC)).hasSize(2);
    assertThat(items(UOB).get(0).suggestion().reviewReasons())
        .anyMatch(r -> r.startsWith("several possible other sides"));
  }

  @Test
  void differentCurrenciesAreNeverPaired() {
    plan.account("broker", "EUR");
    download(OCBC, 21, "-500", "out", transferTo("broker"));
    download("broker", 21, "500", "in", transferTo(OCBC));

    pair();

    assertThat(plan.getTransfers()).isEmpty();
  }

  @Test
  void lateSideOfATransferAlreadyInBanktivityIsNotCreatedAgain() {
    inBanktivity(UOB, 21, "500.00", OCBC, null);
    download(UOB, 22, "500", "Inward Credit-FAST", transferTo(OCBC));

    pair();

    assertThat(items(UOB)).isEmpty();
    assertThat(plan.getAlreadyThere()).hasSize(1);
    assertThat(plan.getAlreadyThere().get(0).otherAccount()).isEqualTo(OCBC);
  }

  @Test
  void existingLineWithItsOwnBankTextOrACategoryIsNotALateSide() {
    inBanktivity(UOB, 21, "500.00", OCBC, "Inward Credit-FAST of another transfer");
    inBanktivity(UOB, 21, "500.00", "Salary", null);
    download(UOB, 21, "500", "Inward Credit-FAST", transferTo(OCBC));

    pair();

    assertThat(plan.getAlreadyThere()).isEmpty();
    assertThat(items(UOB)).hasSize(1);
  }

  @Test
  void nonTransferMatchingAnExistingTransferLineIsKeptAndFlagged() {
    inBanktivity(UOB, 21, "-50.00", OCBC, null);
    download(UOB, 21, "-50", "GROCER", category("grocer", "Groceries"));

    pair();

    assertThat(plan.getAlreadyThere()).isEmpty();
    assertThat(items(UOB).get(0).suggestion().reviewReasons())
        .anyMatch(r -> r.startsWith("maybe already in Banktivity"));
  }

  @Test
  void unpairedTransferSaysWhyItNeedsReview() {
    download(OCBC, 21, "-500", "out", transferTo(UOB));
    download(OCBC, 21, "-700", "out", transferTo("broker"));
    download(OCBC, 21, "-900", "out", transferTo(null));

    pair();

    assertThat(items(OCBC).get(0).suggestion().reviewReasons())
        .containsExactly(
            "transfer: other side not found in uob-checking, not downloaded yet or another account");
    assertThat(items(OCBC).get(1).suggestion().reviewReasons())
        .containsExactly("transfer: broker isn't downloaded, so the other side can't be checked");
    assertThat(items(OCBC).get(2).suggestion().reviewReasons())
        .containsExactly("transfer: other account unknown");
  }

  @Test
  void otherSideInBanktivityWithoutALinkIsReportedAsADoubleCountRisk() {
    inBanktivity(OCBC, 21, "-500", "Unknown", "OTHR-Other 123");
    download(UOB, 21, "500", "in", transferTo(OCBC));

    pair();

    assertThat(items(UOB).get(0).suggestion().reviewReasons())
        .containsExactly(
            "transfer: ocbc-savings already has -500 on 2026-12-21 not linked to uob-checking,"
                + " creating this would count it twice");
  }

  @Test
  void transferIsNeverSuggestedToItsOwnAccount() {
    download(OCBC, 21, "-1200", "GIRO INSU", transferTo(OCBC));

    pair();

    assertThat(items(OCBC).get(0).suggestion().transferAccount()).isNull();
    assertThat(items(OCBC).get(0).suggestion().reviewReasons())
        .containsExactly("transfer: other account unknown");
  }

  @Test
  void possiblePairIsFlaggedOnBothSides() {
    download(OCBC, 9, "123.45", "OTHR sample via PayNow", category("OTHR sample via PayNow", null));
    download(UOB, 9, "-123.45", "PAYNOW-FAST OTHR sample", transferTo("broker"));

    pair();

    assertThat(plan.getTransfers()).isEmpty();
    assertThat(items(OCBC).get(0).suggestion().reviewReasons())
        .containsExactly("maybe a transfer with uob-checking: opposite amount on 2026-12-09");
    assertThat(items(UOB).get(0).suggestion().reviewReasons())
        .contains("maybe a transfer with ocbc-savings: opposite amount on 2026-12-09");
  }
}
