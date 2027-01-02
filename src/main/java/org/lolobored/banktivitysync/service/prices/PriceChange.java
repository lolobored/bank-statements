package org.lolobored.banktivitysync.service.prices;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * What a run would do with a price.
 *
 * @param before the latest price in Banktivity, null when there is none or it can't be read
 * @param unchanged whether it is the same as the price before it, so that it isn't written
 */
public record PriceChange(
    String symbol, LocalDate date, BigDecimal before, BigDecimal price, boolean unchanged) {}
