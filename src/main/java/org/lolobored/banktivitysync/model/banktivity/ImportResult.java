package org.lolobored.banktivitysync.model.banktivity;

/**
 * Outcome of one price import: {@code imported} prices are new, {@code updated} ones replaced a
 * different price for their date, {@code skipped} ones were already in Banktivity.
 */
public record ImportResult(int imported, int updated, int skipped) {}
