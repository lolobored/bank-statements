package org.lolobored.banktivitysync.service.config.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.BanktivityEntry;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.config.ConfigException;
import org.lolobored.banktivitysync.service.config.ConfigReader;

class ConfigValidationServiceImplTest {

  /** An OCBC investment account whose transactions are imported. */
  private static final String INVESTMENT =
      """
      {"id": "Wealth Portfolio", "type": "investment", "banktivityAccount": "ocbc funds",
       "loanAccount": "ocbc loan", "importFrom": "2027-01-01",
       "funds": {"Example Income Fund": "EXMPL"}}\
      """;

  private static final String PRICES_ONLY =
      """
      {"id": "0123456789", "type": "investment", "funds": {"Example Fund": "GLEX"}}\
      """;

  /** A Great Eastern policy whose dividends are imported. */
  private static final String POLICY =
      """
      {"id": "0123456789", "type": "investment", "banktivityAccount": "life insurance",
       "funds": {"Example Fund": "GLEX"}}\
      """;

  /** A Royal London policy whose reinvested dividends are imported. */
  private static final String PENSION =
      """
      {"id": "0123456789", "type": "investment", "banktivityAccount": "life insurance",
       "funds": {"Example Fund": "GLEX"}, "transactionFunds": {"Short Name": "GLEX"}}\
      """;

  private final FakeBanktivity banktivity = new FakeBanktivity();
  private final ConfigValidationServiceImpl service = new ConfigValidationServiceImpl(banktivity);

  // --- valid ---

  @Test
  void validConfigHasNoProblems() throws Exception {
    String account =
        """
        {"id": "360 Account", "type": "debit", "banktivityAccount": "ocbc-savings",
         "currency": "SGD"}\
        """;

    assertThat(problems(site("ocbc", account))).isEmpty();
  }

  @Test
  void anOcbcInvestmentAccountWithTransactions() throws Exception {
    assertThat(problems(site("ocbc", INVESTMENT))).isEmpty();
  }

  @Test
  void aPricesOnlyInvestmentAccount() throws Exception {
    assertThat(problems(site("great eastern", PRICES_ONLY))).isEmpty();
    assertThat(problems(site("ocbc", PRICES_ONLY))).isEmpty();
  }

  @Test
  void aGreatEasternPolicyWithABanktivityAccount() throws Exception {
    assertThat(problems(site("great eastern", POLICY))).isEmpty();
  }

  @Test
  void twoPoliciesMayShareABanktivityAccount() throws Exception {
    String other = POLICY.replace("0123456789", "9876543210");

    assertThat(problems(site("great eastern", POLICY + "," + other))).isEmpty();
  }

  @Test
  void yahooWithFunds() throws Exception {
    assertThat(problems(yahoo("D05.SI", "D05.SI"))).isEmpty();
  }

  @Test
  void aSymbolInAnotherCaseThanBanktivitys() throws Exception {
    assertThat(problems(yahoo("D05.SI", "d05.si"))).isEmpty();
  }

  @Test
  void usernameAndPasswordReplaceBitwarden() throws Exception {
    String json =
        """
        {"uob": {"username": "u", "password": "p",
                 "accounts": [{"id": "1", "banktivityAccount": "uob-checking"}]}}\
        """;

    assertThat(problems(json)).isEmpty();
  }

  @Test
  void theSampleHasNoProblems() throws Exception {
    banktivity.accounts = allBanktivityAccountsOfTheSample();

    assertThat(problems(sample())).isEmpty();
  }

  // --- sites ---

  @Test
  void unknownSite() throws Exception {
    assertThat(problems(site("hsbc", account("1"))))
        .singleElement()
        .asString()
        .contains("Site [hsbc]: unknown site")
        .contains(
            "[amex, comm bank, credit mutuel, great eastern, metro, ocbc, revolut, royal london,"
                + " uob, westpac, yahoo]");
  }

  @Test
  void aSiteWithALoginNeedsCredentials() throws Exception {
    for (String credentials : List.of("", "\"username\": \"u\",", "\"password\": \"p\",")) {
      String json = "{\"uob\": {" + credentials + " \"accounts\": [" + account("1") + "]}}";

      assertThat(problems(json))
          .singleElement()
          .asString()
          .contains("Site [uob]: \"bitwarden\" is required");
    }
  }

  @Test
  void aSiteWithoutAccountNorFund() throws Exception {
    assertThat(problems("{\"uob\": {\"bitwarden\": \"x\"}, \"yahoo\": {}}"))
        .hasSize(2)
        .allMatch(p -> p.contains("nothing to do"));
  }

  @Test
  void siteFundsAreOnlyForYahoo() throws Exception {
    String json = "{\"ocbc\": {\"bitwarden\": \"x\", \"funds\": {\"F\": \"EXMPL\"}}}";

    assertThat(problems(json))
        .singleElement()
        .asString()
        .contains("\"funds\" belongs in an account");
  }

  @Test
  void yahooHasNoAccounts() throws Exception {
    String json =
        """
        {"yahoo": {"funds": {"D05.SI": "d05.si"},
                   "accounts": [{"id": "1", "banktivityAccount": "uob-checking"}]}}\
        """;

    assertThat(problems(json)).singleElement().asString().contains("\"accounts\" isn't used");
  }

  @Test
  void revolutNeedsStatementsDirectory() throws Exception {
    assertThat(problems("{\"revolut\": {\"accounts\": [" + account("1") + "]}}"))
        .singleElement()
        .asString()
        .contains("\"statementsDirectory\" is required");
  }

  @Test
  void disabledSitesAreNotChecked() throws Exception {
    assertThat(problems("{\"hsbc\": {\"enabled\": false}}")).isEmpty();
    assertThat(banktivity.calls).isZero();
  }

  // --- accounts ---

  @Test
  void anAccountNeedsAnId() throws Exception {
    assertThat(problems(site("uob", "{\"banktivityAccount\": \"uob-checking\"}")))
        .singleElement()
        .asString()
        .contains("Site [uob]: an account has no \"id\"");
  }

  @Test
  void anOcbcAccountNeedsAType() throws Exception {
    assertThat(problems(site("ocbc", account("1"))))
        .singleElement()
        .asString()
        .contains("\"type\" (debit, credit or investment) is required");
  }

  @Test
  void fundsNeedAnInvestmentAccount() throws Exception {
    String account =
        """
        {"id": "1", "banktivityAccount": "uob-checking", "funds": {"F": "EXMPL"}}\
        """;

    assertThat(problems(site("uob", account)))
        .singleElement()
        .asString()
        .contains("\"funds\" needs \"type\": \"investment\"");
  }

  @Test
  void anInvestmentAccountNeedsFunds() throws Exception {
    assertThat(problems(site("great eastern", "{\"id\": \"1\", \"type\": \"investment\"}")))
        .singleElement()
        .asString()
        .contains("\"funds\" is required");
  }

  @Test
  void emptyFundNamesAndSymbols() throws Exception {
    String account =
        """
        {"id": "1", "type": "investment", "funds": {"F": "", "": "GLEX", "G": null}}\
        """;

    assertThat(problems(site("great eastern", account)))
        .hasSize(3)
        .allMatch(p -> p.contains("empty name or symbol"));
  }

  @Test
  void anotherAccountNeedsABanktivityAccount() throws Exception {
    assertThat(problems(site("uob", "{\"id\": \"1\"}")))
        .singleElement()
        .asString()
        .contains("Site [uob], account [1]: \"banktivityAccount\" is required");
  }

  @Test
  void importedInvestmentsNeedImportFrom() throws Exception {
    String account = INVESTMENT.replace("\"importFrom\": \"2027-01-01\",", "");

    assertThat(problems(site("ocbc", account)))
        .singleElement()
        .asString()
        .contains("\"importFrom\" is required");
  }

  @Test
  void importFromIsADate() throws Exception {
    assertThat(problems(site("ocbc", INVESTMENT.replace("2027-01-01", "01/01/2027"))))
        .singleElement()
        .asString()
        .contains("must be yyyy-MM-dd");
  }

  @Test
  void importedOcbcInvestmentsNeedALoanAccount() throws Exception {
    String account = INVESTMENT.replace("\"loanAccount\": \"ocbc loan\",", "");

    assertThat(problems(site("ocbc", account)))
        .singleElement()
        .asString()
        .contains("\"loanAccount\" is required");
  }

  @Test
  void aRoyalLondonPolicyWithABanktivityAccount() throws Exception {
    assertThat(problems(site("royal london", PENSION))).isEmpty();
  }

  @Test
  void aRoyalLondonPolicyNeedsTheNamesOfItsTransactions() throws Exception {
    assertThat(problems(site("royal london", POLICY)))
        .singleElement()
        .asString()
        .contains("\"life insurance\" needs \"transactionFunds\"")
        .doesNotContain("0123456789");
  }

  @Test
  void transactionFundsAreOnlyForRoyalLondonPoliciesThatAreImported() throws Exception {
    String pricesOnly = PENSION.replace("\"banktivityAccount\": \"life insurance\",", "");

    for (String json : List.of(site("great eastern", PENSION), site("royal london", pricesOnly))) {
      assertThat(problems(json))
          .singleElement()
          .asString()
          .contains(
              "\"transactionFunds\" only applies to a royal london policy with a"
                  + " \"banktivityAccount\"");
    }
  }

  @Test
  void transactionFundsAreCheckedLikeFunds() throws Exception {
    assertThat(problems(site("royal london", PENSION.replace("\"GLEX\"}}", "\"\"}}"))))
        .singleElement()
        .asString()
        .contains("\"transactionFunds\" has an empty name or symbol");
    assertThat(problems(site("royal london", PENSION.replace("\"GLEX\"}}", "\"TYPO\"}}"))))
        .singleElement()
        .asString()
        .contains("symbol \"TYPO\" of fund \"Short Name\" does not exist");
  }

  @Test
  void aRoyalLondonPolicyHasNoImportFromNorLoanAccount() throws Exception {
    String account =
        PENSION.replace(
            "\"funds\"",
            "\"importFrom\": \"2027-01-01\", \"loanAccount\": \"ocbc loan\", \"funds\"");

    assertThat(problems(site("royal london", account)))
        .hasSize(2)
        .allMatch(p -> p.contains("only applies to an OCBC investment account"));
  }

  @Test
  void aPolicyHasNoImportFromNorLoanAccount() throws Exception {
    String account =
        POLICY.replace(
            "\"funds\"",
            "\"importFrom\": \"2027-01-01\", \"loanAccount\": \"ocbc loan\", \"funds\"");

    assertThat(problems(site("great eastern", account)))
        .hasSize(2)
        .anyMatch(p -> p.contains("\"importFrom\" only applies to an OCBC investment account"))
        .anyMatch(p -> p.contains("\"loanAccount\" only applies to an OCBC investment account"));
  }

  @Test
  void aPolicyWithABanktivityAccountIsAnInvestmentAccount() throws Exception {
    String withoutType = POLICY.replace("\"type\": \"investment\", ", "");
    String debitWithoutFunds =
        """
        {"id": "0123456789", "type": "debit", "banktivityAccount": "life insurance"}\
        """;

    for (String account : List.of(withoutType, debitWithoutFunds)) {
      assertThat(problems(site("great eastern", account)))
          .singleElement()
          .asString()
          .contains("\"life insurance\" needs \"type\": \"investment\"")
          .doesNotContain("0123456789");
    }
  }

  @Test
  void aPricesOnlyInvestmentAccountAtABankWithoutInvestments() throws Exception {
    assertThat(problems(site("uob", PRICES_ONLY)))
        .singleElement()
        .asString()
        .contains("investment accounts are only supported for ocbc, great eastern, royal london");
  }

  @Test
  void anImportedInvestmentAccountAtABankWithoutInvestments() throws Exception {
    assertThat(problems(site("uob", INVESTMENT)))
        .singleElement()
        .asString()
        .contains("investment accounts are only supported for ocbc, great eastern, royal london");
  }

  @Test
  void theLoanAccountExistsInBanktivity() throws Exception {
    assertThat(problems(site("ocbc", INVESTMENT.replace("ocbc loan", "typo"))))
        .singleElement()
        .asString()
        .contains("\"loanAccount\" \"typo\" does not exist");
  }

  @Test
  void importSettingsNeedAnImportedInvestmentAccount() throws Exception {
    String forgotten = INVESTMENT.replace("\"banktivityAccount\": \"ocbc funds\",", "");

    assertThat(problems(site("ocbc", forgotten)))
        .hasSize(2)
        .anyMatch(p ->
            p.contains(
                "\"importFrom\" only applies to an investment account with a"
                    + " \"banktivityAccount\""))
        .anyMatch(p ->
            p.contains(
                "\"loanAccount\" only applies to an investment account with a"
                    + " \"banktivityAccount\""));
  }

  @Test
  void importSettingsOnAnotherAccount() throws Exception {
    String account =
        """
        {"id": "1", "banktivityAccount": "uob-checking", "importFrom": "2027-01-01",
         "loanAccount": "ocbc loan"}\
        """;

    assertThat(problems(site("uob", account)))
        .hasSize(2)
        .allMatch(p -> p.contains("only applies to an investment account"));
  }

  @Test
  void idsThatOnlyDifferBySpacesHyphensOrCaseAtOneSite() throws Exception {
    for (String other : List.of("ab12", "AB 12", "AB12")) {
      assertThat(problems(site("uob", account("AB-12") + "," + account(other))))
          .as(other)
          .singleElement()
          .asString()
          .contains("listed twice");
    }
  }

  @Test
  void idsOfTwoSitesAreComparedExactly() throws Exception {
    String json =
        "{\"uob\": {\"bitwarden\": \"x\", \"accounts\": ["
            + account("AB-12")
            + "]}, \"metro\": {\"bitwarden\": \"x\", \"accounts\": ["
            + account("ab12")
            + "]}}";

    assertThat(problems(json)).isEmpty();
  }

  @Test
  void anUnknownSymbolInAnAccount() throws Exception {
    assertThat(problems(site("ocbc", INVESTMENT.replace("EXMPL", "nope"))))
        .singleElement()
        .asString()
        .contains("account [Wealth Portfolio]")
        .contains("\"nope\"")
        .contains("Example Income Fund")
        .contains("[D05.SI, EXMPL, GLEX, RLEX]");
  }

  @Test
  void anUnknownSymbolAtYahoo() throws Exception {
    assertThat(problems(yahoo("ABC.SI", "xyz")))
        .singleElement()
        .asString()
        .contains("\"xyz\"")
        .contains("ABC.SI")
        .contains("[D05.SI, EXMPL, GLEX, RLEX]");
  }

  @Test
  void securitiesAreReadOnce() throws Exception {
    String json =
        "{\"ocbc\": {\"bitwarden\": \"x\", \"accounts\": ["
            + INVESTMENT
            + "]}, \"yahoo\": {\"funds\": {\"D05.SI\": \"d05.si\"}}}";

    assertThat(problems(json)).isEmpty();
    assertThat(banktivity.securitiesCalls).isEqualTo(1);
  }

  @Test
  void securitiesAreNotReadWithoutFunds() throws Exception {
    problems(site("uob", account("1")));

    assertThat(banktivity.securitiesCalls).isZero();
  }

  @Test
  void anAccountListedTwice() throws Exception {
    assertThat(problems(site("uob", account("1") + "," + account("1"))))
        .singleElement()
        .asString()
        .contains("listed twice");
  }

  @Test
  void twoOcbcIdsThatAreTheSameOnTheWebsite() throws Exception {
    String accounts =
        """
        {"id": "360 Account", "type": "debit", "banktivityAccount": "ocbc-savings"},
        {"id": "360-account", "type": "debit", "banktivityAccount": "ocbc-savings"}\
        """;

    assertThat(problems(site("ocbc", accounts)))
        .singleElement()
        .asString()
        .contains("listed twice");
  }

  /** Statements and their settings are found by id, whichever site they come from. */
  @Test
  void theSameIdAtTwoSites() throws Exception {
    String json =
        """
        {"uob": {"bitwarden": "x",
                 "accounts": [{"id": "AB-1", "banktivityAccount": "uob-checking"}]},
         "ocbc": {"bitwarden": "x",
                  "accounts": [{"id": "AB-1", "type": "debit",
                                "banktivityAccount": "ocbc-savings"}]}}\
        """;

    assertThat(problems(json)).singleElement().asString().contains("listed twice");
  }

  @Test
  void badFieldValues() throws Exception {
    String account =
        """
        {"id": "1", "type": "savings", "banktivityAccount": "uob-checking", "currency": "XYZ1",
         "dateTolerance": -1, "descriptionSimilarity": 1.5}\
        """;

    assertThat(problems(site("uob", account)))
        .hasSize(4)
        .anySatisfy(p -> assertThat(p).contains("must be debit, credit or investment"))
        .anySatisfy(p -> assertThat(p).contains("not an ISO 4217 code"))
        .anySatisfy(p -> assertThat(p).contains("\"dateTolerance\" must be 0 or more"))
        .anySatisfy(p -> assertThat(p).contains("\"descriptionSimilarity\" must be above 0"));
  }

  // --- Banktivity ---

  @Test
  void banktivityAccountMissingFromBanktivity() throws Exception {
    banktivity.accounts = Set.of("ocbc-savings", "uob-checking");
    String account = "{\"id\": \"1\", \"banktivityAccount\": \"uob-typo\"}";

    assertThat(problems(site("uob", account)))
        .singleElement()
        .asString()
        .contains("Site [uob], account [1]: \"banktivityAccount\" \"uob-typo\" does not exist")
        .contains("[ocbc-savings, uob-checking]");
  }

  @Test
  void banktivityUnreadable() throws Exception {
    banktivity.failure = new BanktivityException("banktivity-cli failed: No such file");

    assertThat(problems(site("uob", account("1"))))
        .singleElement()
        .asString()
        .contains("Banktivity could not be read")
        .contains("No such file");
  }

  @Test
  void unreadableBanktivityIsReportedOnce() throws Exception {
    banktivity.failure = new BanktivityException("banktivity-cli failed");
    banktivity.securitiesFailure = banktivity.failure;

    assertThat(problems(site("ocbc", INVESTMENT)))
        .singleElement()
        .asString()
        .contains("Banktivity could not be read");
  }

  private List<String> problems(String json) throws ConfigException {
    return service.validate(ConfigReader.read(json));
  }

  private static String site(String name, String accounts) {
    return "{\"" + name + "\": {\"bitwarden\": \"x\", \"accounts\": [" + accounts + "]}}";
  }

  private static String account(String id) {
    return "{\"id\": \"" + id + "\", \"banktivityAccount\": \"uob-checking\"}";
  }

  private static String yahoo(String ticker, String symbol) {
    return "{\"yahoo\": {\"funds\": {\"" + ticker + "\": \"" + symbol + "\"}}}";
  }

  private static String sample() throws IOException {
    return Files.readString(Path.of("banktivity-sync.json.sample"));
  }

  private static Set<String> allBanktivityAccountsOfTheSample()
      throws IOException, ConfigException {
    return ConfigReader.read(sample()).stream()
        .flatMap(s -> s.getAccounts().stream())
        .flatMap(a -> Stream.of(a.getBanktivityAccount(), a.getLoanAccount()))
        .filter(Objects::nonNull)
        .collect(Collectors.toSet());
  }

  private static class FakeBanktivity implements BanktivityService {

    Set<String> symbols = Set.of("EXMPL", "GLEX", "D05.SI", "RLEX");
    BanktivityException securitiesFailure;
    int securitiesCalls;

    @Override
    public List<BanktivityTrade> trades(String accountName, LocalDate from) {
      throw new UnsupportedOperationException();
    }

    @Override
    public List<org.lolobored.banktivitysync.model.banktivity.Security> securities() {
      securitiesCalls++;
      if (securitiesFailure != null) throw securitiesFailure;
      return symbols.stream()
          .sorted()
          .map(s ->
              new org.lolobored.banktivitysync.model.banktivity.Security(s, "Security " + s, "SGD"))
          .toList();
    }

    @Override
    public java.util.Optional<org.lolobored.banktivitysync.model.banktivity.StoredPrice>
        latestPrice(String symbol, LocalDate date) {
      throw new UnsupportedOperationException();
    }

    BanktivityException failure;
    Set<String> accounts =
        Set.of("ocbc-savings", "uob-checking", "ocbc funds", "ocbc loan", "life insurance");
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
