package org.lolobored.banktivitysync.service.prices;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A fund's price on a site, under the symbol Banktivity knows it by. */
public record FundPrice(String symbol, String fund, BigDecimal price, LocalDate date) {}
