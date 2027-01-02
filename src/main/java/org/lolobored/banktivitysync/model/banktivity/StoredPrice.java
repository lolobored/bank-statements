package org.lolobored.banktivitysync.model.banktivity;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A price in Banktivity's history, as stored: a binary float, so 61.63 can be 61.62999…95. */
public record StoredPrice(LocalDate date, BigDecimal price) {}
