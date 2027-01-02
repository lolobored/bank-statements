package org.lolobored.banktivitysync.model.banktivity;

import java.time.LocalDate;
import java.util.List;

/** A transaction as it is in Banktivity now; its category line, if any, has no memo. */
public record StoredTransaction(
    long id, LocalDate date, String title, List<NewTransaction.Line> lines) {}
