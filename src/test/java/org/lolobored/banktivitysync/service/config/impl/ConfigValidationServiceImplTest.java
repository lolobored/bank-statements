package org.lolobored.banktivitysync.service.config.impl;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Bank;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;

class ConfigValidationServiceImplTest {

  private static final Set<String> SUPPORTED = Set.of("ocbc", "uob", "revolut", "metro");

  private final FakeBanktivity banktivity = new FakeBanktivity();
  private final ConfigValidationServiceImpl service = new ConfigValidationServiceImpl(banktivity);

  @Test
  void validConfigHasNoProblems() throws Exception {
    Account acc =
        new ObjectMapper()
            .readValue(
                "{\"accountId\":\"501-234567-001\",\"accountName\":\"360 Account\"}",
                Account.class);
    acc.setType("DEBIT");
    acc.setBanktivityAccount("ocbc-savings");
    acc.setCurrency("SGD");

    assertThat(service.validate(List.of(bank("ocbc", acc)), SUPPORTED)).isEmpty();
  }

  @Test
  void validInvestmentAccount() throws Exception {
    banktivity.accounts = Set.of("ocbc funds", "ocbc loan");

    assertThat(service.validate(List.of(bank("ocbc", investment())), SUPPORTED)).isEmpty();
  }

  @Test
  void investmentSettingsAreRequired() throws Exception {
    banktivity.accounts = Set.of("ocbc funds");
    Account acc = investment();
    acc.setFunds(null);
    acc.setLoanAccount(null);
    acc.setImportFrom(null);

    assertThat(service.validate(List.of(bank("ocbc", acc)), SUPPORTED))
        .hasSize(3)
        .anyMatch(p -> p.contains("\"funds\" is required"))
        .anyMatch(p -> p.contains("\"loanAccount\" is required"))
        .anyMatch(p -> p.contains("\"importFrom\" is required"));
  }

  @Test
  void wrongInvestmentSettings() throws Exception {
    banktivity.accounts = Set.of("ocbc funds");
    Account acc = investment();
    acc.setImportFrom("01/01/2027");

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED))
        .hasSize(3)
        .anyMatch(p -> p.contains("only supported for OCBC"))
        .anyMatch(p -> p.contains("must be yyyy-MM-dd"))
        .anyMatch(p -> p.contains("\"loanAccount\" \"ocbc loan\" does not exist"));
  }

  private static Account investment() throws Exception {
    return new ObjectMapper()
        .readValue(
            """
            {"accountId": "wealth-1", "accountName": "Wealth Portfolio", "type": "INVESTMENT",
             "banktivityAccount": "ocbc funds", "loanAccount": "ocbc loan",
             "importFrom": "2027-01-01", "funds": {"Example Income Fund": "EXMPL"}}
            """,
            Account.class);
  }

  @Test
  void unknownBankName() {
    assertThat(service.validate(List.of(bank("hsbc", account("1"))), SUPPORTED))
        .singleElement()
        .asString()
        .contains("Bank [hsbc]: unknown bank name")
        .contains("[metro, ocbc, revolut, uob]");
  }

  @Test
  void disabledBanksAreNotChecked() {
    Bank bank = bank("hsbc", account(null));
    bank.setEnabled(false);

    assertThat(service.validate(List.of(bank), SUPPORTED)).isEmpty();
  }

  @Test
  void missingAccountsAndAccountId() {
    Bank noAccounts = bank("uob");
    noAccounts.setAccounts(null);

    assertThat(service.validate(List.of(noAccounts, bank("metro", account(null))), SUPPORTED))
        .containsExactly(
            "Bank [uob]: \"accounts\" is missing. Use [] if the bank has none to list.",
            "Bank [metro]: an account has no \"accountId\".");
  }

  @Test
  void ocbcNeedsAccountNameAndType() {
    assertThat(service.validate(List.of(bank("ocbc", account("1"))), SUPPORTED))
        .anySatisfy(p -> assertThat(p).contains("\"accountName\" is required for OCBC"))
        .anySatisfy(
            p -> assertThat(p).contains("\"type\" (DEBIT, CREDIT or INVESTMENT) is required"));
  }

  @Test
  void revolutNeedsStatementsDirectory() {
    assertThat(service.validate(List.of(bank("revolut")), SUPPORTED))
        .singleElement()
        .asString()
        .contains("\"statementsDirectory\" is required");
  }

  @Test
  void badFieldValues() {
    Account acc = account("1");
    acc.setType("SAVINGS");
    acc.setCurrency("XYZ1");
    acc.setDateTolerance(-1);
    acc.setDescriptionSimilarity(1.5);

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED))
        .hasSize(4)
        .anySatisfy(p -> assertThat(p).contains("must be DEBIT, CREDIT or INVESTMENT"))
        .anySatisfy(p -> assertThat(p).contains("not an ISO 4217 code"))
        .anySatisfy(p -> assertThat(p).contains("\"dateTolerance\" must be 0 or more"))
        .anySatisfy(p -> assertThat(p).contains("\"descriptionSimilarity\" must be above 0"));
  }

  @Test
  void duplicateAccount() {
    assertThat(service.validate(List.of(bank("uob", account("1"), account("1"))), SUPPORTED))
        .singleElement()
        .asString()
        .contains("listed twice");
  }

  @Test
  void banktivityAccountIsRequired() {
    Account acc = account("1");
    acc.setBanktivityAccount(null);

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED))
        .singleElement()
        .asString()
        .contains("Bank [uob], account [1]: \"banktivityAccount\" is required");
  }

  @Test
  void olderDedupSettingIsStillAccepted() throws Exception {
    Account acc =
        new ObjectMapper()
            .readValue(
                "{\"accountId\":\"1\",\"dedup\":true,\"banktivityAccount\":\"uob-checking\"}",
                Account.class);

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED)).isEmpty();
  }

  @Test
  void banktivityAccountMissingFromBanktivity() {
    Account acc = account("1");
    acc.setBanktivityAccount("uob-typo");

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED))
        .singleElement()
        .asString()
        .contains("Bank [uob], account [1]: \"banktivityAccount\" \"uob-typo\" does not exist")
        .contains("[ocbc-savings, uob-checking]");
  }

  @Test
  void banktivityUnreadable() {
    banktivity.failure = new BanktivityException("banktivity-cli failed: No such file");
    Account acc = account("1");
    acc.setBanktivityAccount("uob-checking");

    assertThat(service.validate(List.of(bank("uob", acc)), SUPPORTED))
        .singleElement()
        .asString()
        .contains("Banktivity could not be read")
        .contains("No such file");
  }

  @Test
  void banktivityIsNotReadWhenNoBankIsEnabled() {
    Bank bank = bank("uob", account("1"));
    bank.setEnabled(false);

    service.validate(List.of(bank), SUPPORTED);

    assertThat(banktivity.calls).isZero();
  }

  private static Bank bank(String name, Account... accounts) {
    Bank bank = new Bank();
    bank.setName(name);
    bank.setAccounts(new ArrayList<>(List.of(accounts)));
    return bank;
  }

  private static Account account(String id) {
    Account account = new Account();
    account.setAccountId(id);
    account.setBanktivityAccount("uob-checking");
    return account;
  }

  private static class FakeBanktivity implements BanktivityService {

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.Security> securities() {
      throw new UnsupportedOperationException();
    }

    @Override
    public java.util.Optional<org.lolobored.banktivitysync.model.banktivity.StoredPrice>
        latestPrice(String symbol, LocalDate date) {
      throw new UnsupportedOperationException();
    }

    BanktivityException failure;
    Set<String> accounts = Set.of("ocbc-savings", "uob-checking");
    int calls;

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
      calls++;
      if (failure != null) throw failure;
      return accounts;
    }

    @Override
    public List<BanktivityEntry> findEntries(
        String accountName, LocalDate from, LocalDate to, Set<BigDecimal> amountsOfInterest) {
      return List.of();
    }
  }
}
