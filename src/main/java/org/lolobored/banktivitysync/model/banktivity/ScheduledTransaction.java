package org.lolobored.banktivitysync.model.banktivity;

import java.math.BigDecimal;

/**
 * One revision of a scheduled transaction.
 *
 * @param recurringId the schedule it belongs to: changing a schedule in Banktivity adds a revision
 */
public record ScheduledTransaction(
    long id, long recurringId, BigDecimal amount, long templateId, String title) {}
