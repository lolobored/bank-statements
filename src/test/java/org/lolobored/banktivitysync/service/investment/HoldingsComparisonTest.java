package org.lolobored.banktivitysync.service.investment;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.banktivity.InvestmentPosition;

class HoldingsComparisonTest {

  /** The config may write a symbol in another case than Banktivity's. */
  @Test
  void symbolsAreTheSameWhateverTheirCase() {
    InvestmentDownload bank =
        new InvestmentDownload(
            List.of(), List.of(), BigDecimal.ZERO, Map.of("Example Income Fund", BigDecimal.TEN));

    assertThat(
            HoldingsComparison.differences(
                bank,
                new InvestmentPosition(BigDecimal.ZERO, Map.of("EXMPL", BigDecimal.TEN)),
                Map.of("Example Income Fund", "exmpl")))
        .isEmpty();
  }
}
