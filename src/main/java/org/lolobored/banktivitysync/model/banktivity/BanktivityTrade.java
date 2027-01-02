package org.lolobored.banktivitysync.model.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Units bought or sold, as Banktivity has them.
 *
 * @param units negative for a sale
 * @param amount negative for a purchase
 */
public record BanktivityTrade(LocalDate date, String symbol, BigDecimal units, BigDecimal amount) {}
