package org.lolobored.banktivitysync.service.sites;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.config.ConfigException;
import org.lolobored.banktivitysync.service.config.ConfigReader;

class WantedTest {

  private static final Wanted NOTHING = new Wanted(false, false);

  @Test
  void aBankHasOnlyTransactions() throws Exception {
    Site uob = site("{\"uob\": {\"accounts\": [{\"id\": \"1\", \"banktivityAccount\": \"a\"}]}}");

    assertThat(Wanted.of(uob, Only.EVERYTHING)).isEqualTo(new Wanted(true, false));
    assertThat(Wanted.of(uob, Only.PRICES)).isEqualTo(NOTHING);
    assertThat(Wanted.of(uob, Only.TRANSACTIONS)).isEqualTo(new Wanted(true, false));
  }

  @Test
  void aSiteWithCashAndWealthAccountsHasBoth() throws Exception {
    Site ocbc =
        site(
            """
            {"ocbc": {"accounts": [
                {"id": "1", "type": "debit", "banktivityAccount": "a"},
                {"id": "2", "type": "investment", "funds": {"F": "f"}}]}}
            """);

    assertThat(Wanted.of(ocbc, Only.EVERYTHING)).isEqualTo(new Wanted(true, true));
    assertThat(Wanted.of(ocbc, Only.PRICES)).isEqualTo(new Wanted(false, true));
    assertThat(Wanted.of(ocbc, Only.TRANSACTIONS)).isEqualTo(new Wanted(true, false));
  }

  @Test
  void anInvestmentAccountWithoutABanktivityAccountOnlyHasPrices() throws Exception {
    assertPricesOnly(
        site(
            """
            {"great eastern": {"accounts": [
                {"id": "1", "type": "investment", "funds": {"F": "f"}}]}}
            """));
  }

  @Test
  void aPolicyWithABanktivityAccountHasBoth() throws Exception {
    Site greatEastern =
        site(
            """
            {"great eastern": {"accounts": [
                {"id": "1", "type": "investment", "banktivityAccount": "life insurance",
                 "funds": {"F": "f"}}]}}
            """);

    assertThat(Wanted.of(greatEastern, Only.EVERYTHING)).isEqualTo(new Wanted(true, true));
    assertThat(Wanted.of(greatEastern, Only.PRICES)).isEqualTo(new Wanted(false, true));
    assertThat(Wanted.of(greatEastern, Only.TRANSACTIONS)).isEqualTo(new Wanted(true, false));
  }

  @Test
  void aSitesOwnFundsArePrices() throws Exception {
    assertPricesOnly(site("{\"yahoo\": {\"funds\": {\"D05.SI\": \"d05.si\"}}}"));
  }

  @Test
  void nothingIsNeitherTransactionsNorPrices() {
    assertThat(NOTHING.nothing()).isTrue();
    assertThat(new Wanted(true, false).nothing()).isFalse();
    assertThat(new Wanted(false, true).nothing()).isFalse();
  }

  private static void assertPricesOnly(Site site) {
    assertThat(Wanted.of(site, Only.EVERYTHING)).isEqualTo(new Wanted(false, true));
    assertThat(Wanted.of(site, Only.PRICES)).isEqualTo(new Wanted(false, true));
    assertThat(Wanted.of(site, Only.TRANSACTIONS)).isEqualTo(NOTHING);
  }

  private static Site site(String json) throws ConfigException {
    return ConfigReader.read(json).get(0);
  }
}
