package org.lolobored.banktivitysync.service.prices;

import java.math.BigDecimal;

/**
 * A fund as a site's page shows it.
 *
 * @param price null when the site shows none
 */
public record FundRow(String name, BigDecimal price) {}
