package org.lolobored.banktivitysync.model.banktivity;

import java.util.List;

/**
 * Outcome of a price sync, in prices: imported, updated because Banktivity had another price for
 * their date, unchanged since the latest price in Banktivity, and left in the pending file.
 *
 * @param problems what kept prices from being written or recorded, for the user
 * @param pendingSaved false when the pending file couldn't be updated at the end
 */
public record SyncSummary(
    int imported,
    int updated,
    int unchanged,
    int pending,
    List<String> problems,
    boolean pendingSaved) {

  public SyncSummary(int imported, int updated, int unchanged, int pending) {
    this(imported, updated, unchanged, pending, List.of(), true);
  }
}
