package org.lolobored.banktivitysync.service.sites.prices;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.config.ConfigReader;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.sites.SiteResult;

class PolicyPricesTest {

  @Test
  void everyAccountWithFundsIsReadAsAPolicy() throws Exception {
    Site site =
        ConfigReader.read(
                """
                {"great eastern": {"accounts": [
                    {"id": "111", "type": "investment", "funds": {"Example Growth": "exgr"}},
                    {"id": "222"},
                    {"id": "333", "type": "investment",
                     "funds": {"Example Bond": "exbd", "Example Cash": "excs"}}]}}
                """)
            .get(0);
    List<String> read = new ArrayList<>();

    SiteResult result =
        PolicyPrices.read(
            site,
            policy -> {
              read.add(policy);
              return List.of(
                  new FundRow("GL Example Growth", new BigDecimal("1.5")),
                  new FundRow("GL Example Bond", new BigDecimal("2")));
            });

    assertThat(read).containsExactly("111", "333");
    assertThat(result.prices())
        .containsExactly(
            new FundPrice("exgr", "Example Growth", new BigDecimal("1.5"), LocalDate.now()),
            new FundPrice("exbd", "Example Bond", new BigDecimal("2"), LocalDate.now()));
    assertThat(result.problems()).singleElement().asString().contains("[Example Cash]");
    assertThat(result.statements()).isEmpty();
  }
}
