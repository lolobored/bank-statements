package org.lolobored.banktivitysync.service.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.assertj.core.api.Assertions.entry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;

class ConfigReaderTest {

  @Test
  void readsSitesInOrderWithTheirDefaults() throws Exception {
    List<Site> sites =
        read(
            """
            { // comment
              "uob": {"bitwarden": "UOB", "accounts": [{"id": "1", "banktivityAccount": "uob current"},]},
              /* a block comment */
              "yahoo": {"funds": {"D05.SI": "d05.si"}},
            }\
            """);
    assertThat(sites).extracting(Site::getName).containsExactly("uob", "yahoo");
    assertThat(sites.get(0).getUrl()).startsWith("https://pib.uob.com.sg/");
    assertThat(sites.get(0).getWaitTime()).isEqualTo(60);
    assertThat(sites.get(1).getFunds()).containsExactly(entry("D05.SI", "d05.si"));
  }

  @Test
  void sitesHaveTheirOwnWaitTimeAndUrl() throws Exception {
    List<Site> sites = read("{\"great eastern\": {}, \"royal london\": {}, \"revolut\": {}}");

    assertThat(sites).extracting(Site::getWaitTime).containsExactly(120, 120, 60);
    assertThat(sites)
        .extracting(Site::getUrl)
        .containsExactly(
            "https://uip.greateasternlife.com/econnect-new/#/login",
            "https://loading.royallondon.com/",
            null);
  }

  @Test
  void urlAndWaitTimeCanBeSet() throws Exception {
    Site site = read("{\"uob\": {\"url\": \"https://example.com\", \"waitTime\": 5}}").get(0);
    assertThat(site.getUrl()).isEqualTo("https://example.com");
    assertThat(site.getWaitTime()).isEqualTo(5);
  }

  @Test
  void readsEveryField() throws Exception {
    Site site =
        read("""
        {"ocbc": {"enabled": true, "bitwarden": "OCBC", "username": "u", "password": "p",
          "securityCode": "c", "securityPin": "pin", "statementsDirectory": "/tmp/x",
          "otp": {"sender": "S", "keyword": "K"},
          "accounts": [{"id": "a", "type": "investment", "banktivityAccount": "b",
            "loanAccount": "l", "importFrom": "2027-01-01", "funds": {"F": "s"},
            "currency": "SGD", "dateTolerance": 3, "descriptionSimilarity": 0.5}]}}\
        """)
            .get(0);

    assertThat(site.getBitwarden()).isEqualTo("OCBC");
    assertThat(site.getUsername()).isEqualTo("u");
    assertThat(site.getPassword()).isEqualTo("p");
    assertThat(site.getSecurityCode()).isEqualTo("c");
    assertThat(site.getSecurityPin()).isEqualTo("pin");
    assertThat(site.getStatementsDirectory()).isEqualTo("/tmp/x");
    assertThat(site.getOtp()).isEqualTo(new Site.Otp("S", "K"));
    Account account = site.getAccounts().get(0);
    assertThat(account.getId()).isEqualTo("a");
    assertThat(account.getBanktivityAccount()).isEqualTo("b");
    assertThat(account.getLoanAccount()).isEqualTo("l");
    assertThat(account.getImportFrom()).isEqualTo("2027-01-01");
    assertThat(account.getFunds()).containsExactly(entry("F", "s"));
    assertThat(account.getCurrency()).isEqualTo("SGD");
    assertThat(account.getDateTolerance()).isEqualTo(3);
    assertThat(account.getDescriptionSimilarity()).isEqualTo(0.5);
    assertThat(account.importsTransactions()).isTrue();
  }

  @Test
  void accountsAndFundsAreNeverNull() throws Exception {
    assertThat(read("{\"uob\": {}, \"ocbc\": {\"accounts\": null, \"funds\": null}}"))
        .allSatisfy(site -> {
          assertThat(site.getAccounts()).isEmpty();
          assertThat(site.getFunds()).isEmpty();
        });
    Account account =
        read("{\"uob\": {\"accounts\": [{\"id\": \"1\", \"funds\": null}]}}")
            .get(0)
            .getAccounts()
            .get(0);
    assertThat(account.getFunds()).isEmpty();
    assertThat(account.importsTransactions()).isFalse();
  }

  @Test
  void typeIsAcceptedInAnyCase() throws Exception {
    assertThat(
            read("{\"ocbc\": {\"accounts\": [{\"id\": \"a\", \"type\": \"Debit\"}]}}")
                .get(0)
                .getAccounts()
                .get(0)
                .getType())
        .isEqualTo(Account.DEBIT);
  }

  @Test
  void disabledSitesAreLeftOutWhateverTheyContain() throws Exception {
    assertThat(read("{\"uob\": {\"enabled\": false, \"nonsense\": 1}}")).isEmpty();
  }

  @Test
  void onlyThePoliciesOfADisabledGreatEasternAreKept() throws Exception {
    ConfigReader.Config config =
        ConfigReader.readConfig(
            """
            {"uob": {"accounts": [{"id": "1", "banktivityAccount": "joint"}]},
             "ocbc": {"enabled": false, "accounts": [
                 {"id": "2", "type": "investment", "banktivityAccount": "funds"}]},
             "royal london": {"enabled": false, "accounts": [
                 {"id": "3", "type": "investment", "banktivityAccount": "pension"}]},
             "great eastern": {"enabled": false, "nonsense": 1, "waitTime": "x", "accounts": [
                 {"id": "0123456789", "banktivityAccount": "life insurance", "funds": 3, "x": 1},
                 {"id": "0987654321", "funds": {"F": "s"}},
                 {"id": "1111111111", "banktivityAccount": " "},
                 {"id": " ", "banktivityAccount": "life insurance"},
                 {"banktivityAccount": "life insurance"},
                 null,
                 "text"]}}
            """);

    assertThat(config.sites()).extracting(Site::getName).containsExactly("uob");
    assertThat(config.disabledPolicies())
        .singleElement()
        .satisfies(policy -> {
          assertThat(policy.getId()).isEqualTo("0123456789");
          assertThat(policy.getBanktivityAccount()).isEqualTo("life insurance");
          assertThat(policy.getFunds()).isEmpty();
        });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"great eastern\": {\"enabled\": false}}",
        "{\"great eastern\": {\"enabled\": false, \"accounts\": 3}}",
        "{\"great eastern\": {\"accounts\": [{\"id\": \"1\", \"banktivityAccount\": \"l\"}]}}"
      })
  void otherwiseThereIsNoDisabledPolicy(String json) throws Exception {
    assertThat(ConfigReader.readConfig(json).disabledPolicies()).isEmpty();
  }

  @Test
  void enabledMustBeABoolean() {
    assertThat(problems("{\"uob\": {\"enabled\": \"false\"}}"))
        .singleElement()
        .asString()
        .contains("[uob]")
        .contains("\"enabled\" must be true or false");
  }

  @Test
  void unknownFieldsAreAllReportedWithTheirSite() {
    assertThat(
            problems(
                """
                {"uob": {"bitwardenItemName": "x"}, "ocbc": {"accounts": [{"id": "1", "banktivitySuffix": "y"}]}}\
                """))
        .hasSize(2)
        .anyMatch(p -> p.contains("[uob]") && p.contains("\"bitwardenItemName\""))
        .anyMatch(p -> p.contains("[ocbc]") && p.contains("\"banktivitySuffix\""));
  }

  @Test
  void severalUnknownFieldsOfOneSiteAreAllReported() {
    assertThat(
            problems(
                "{\"uob\": {\"name\": \"x\", \"dedup\": true, \"otp\": {\"from\": \"y\"},"
                    + " \"accounts\": [{\"accountId\": \"1\"}]}}"))
        .hasSize(4)
        .allMatch(p -> p.contains("[uob]") && p.contains("unknown field"));
  }

  @Test
  void wrongValuesAreReportedWithTheirSiteAndField() {
    assertThat(
            problems(
                "{\"uob\": {\"waitTime\": \"long\"}, \"ocbc\": [], \"amex\": {\"accounts\": [null]}}"))
        .hasSize(3)
        .anyMatch(p -> p.contains("[uob]") && p.contains("\"waitTime\""))
        .anyMatch(p -> p.contains("[ocbc]") && p.contains("{"))
        .anyMatch(p -> p.contains("[amex]") && p.contains("\"accounts\""));
  }

  /** Problems are logged, so they never quote what the file says. */
  @Test
  void aPasswordIsNeverQuoted() {
    for (String password :
        List.of(
            "hunter2",
            "\"hunter2\\q\"",
            "\"ab\"hunter2\"",
            "[\"hunter2\"]",
            "{\"hunter2\": \"hunter2\"}")) {
      ConfigException e =
          catchThrowableOfType(
              ConfigException.class,
              () -> ConfigReader.read("{\"uob\": {\"password\": " + password + "}}"));

      assertThat(e.problems()).as(password).isNotEmpty();
      assertThat(e.getMessage()).as(password).doesNotContain("hunter2").doesNotContain("'q'");
      assertThat(String.join(" ", e.problems())).as(password).doesNotContain("hunter2");
      assertThat(e.getCause()).isNull();
    }
  }

  @Test
  void aValueOfTheWrongTypeIsReportedWithoutIt() {
    assertThat(problems("{\"uob\": {\"password\": [\"x\"]}}"))
        .containsExactly("Site [uob]: \"password\" has the wrong type.");
  }

  /** None of these may be rounded, emptied or turned into the default. */
  @Test
  void numbersMustBeNumbers() {
    for (String value : List.of("\"\"", "\" \"", "\"5\"", "true", "[]")) {
      for (String field : List.of("waitTime", "dateTolerance", "descriptionSimilarity")) {
        assertNumberRefused(field, value);
      }
    }
    for (String field : List.of("waitTime", "dateTolerance")) {
      assertNumberRefused(field, "0.9");
      assertNumberRefused(field, "99999999999");
    }
  }

  private static void assertNumberRefused(String field, String value) {
    String json =
        field.equals("waitTime")
            ? "{\"uob\": {\"waitTime\": " + value + "}}"
            : "{\"uob\": {\"accounts\": [{\"id\": \"1\", \"" + field + "\": " + value + "}]}}";

    assertThatThrownBy(() -> ConfigReader.read(json))
        .as(json)
        .isInstanceOf(ConfigException.class)
        .hasMessageContaining("[uob]")
        .hasMessageContaining("\"" + field + "\"");
  }

  @Test
  void aRepeatedKeyIsAnError() {
    assertThat(problems("{\"uob\": {}, \"uob\": {}}")).singleElement().asString().contains("uob");
    assertThat(problems("{\"yahoo\": {\"funds\": {\"ABC\": \"1\", \"ABC\": \"2\"}}}"))
        .singleElement()
        .asString()
        .contains("ABC");
  }

  @Test
  void aSyntaxErrorGivesItsLineAndColumn() {
    assertThat(problems("{\n\"uob\": {,}\n}"))
        .singleElement()
        .asString()
        .contains("line 2, column ");
  }

  @Test
  void nothingMayFollowTheSites() {
    assertThat(problems("{\"uob\": {}}, \"ocbc\": {}}")).hasSize(1);
  }

  @Test
  void anOldFileIsRecognised() {
    assertThat(problems("[{\"name\": \"uob\", \"accounts\": []}]"))
        .singleElement()
        .asString()
        .contains("old format")
        .contains("README");
  }

  @Test
  void anEmptyFileIsAnError() {
    assertThat(problems("")).singleElement().asString().contains("{");
  }

  @Test
  void theSampleListsEverySite() throws IOException, ConfigException {
    assertThat(read(Files.readString(Path.of("banktivity-sync.json.sample"))))
        .extracting(Site::getName)
        .containsExactlyInAnyOrder(
            "metro",
            "amex",
            "credit mutuel",
            "comm bank",
            "westpac",
            "uob",
            "ocbc",
            "revolut",
            "great eastern",
            "royal london",
            "yahoo");
  }

  private static List<Site> read(String json) throws ConfigException {
    return ConfigReader.read(json);
  }

  private static List<String> problems(String json) {
    return catchThrowableOfType(ConfigException.class, () -> ConfigReader.read(json)).problems();
  }
}
