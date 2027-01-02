package org.lolobored.banktivitysync.model.banktivity;

/**
 * Outcome of a price sync, in prices: imported, updated because Banktivity had another price for
 * their date, unchanged since the latest price in Banktivity, and left in the pending file.
 */
public record SyncSummary(int imported, int updated, int unchanged, int pending) {}
