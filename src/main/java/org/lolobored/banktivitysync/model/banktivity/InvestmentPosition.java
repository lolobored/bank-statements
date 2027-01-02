package org.lolobored.banktivitysync.model.banktivity;

import java.math.BigDecimal;
import java.util.Map;

/** What an investment account holds in Banktivity: its cash, and units by security symbol. */
public record InvestmentPosition(BigDecimal cash, Map<String, BigDecimal> unitsBySymbol) {}
