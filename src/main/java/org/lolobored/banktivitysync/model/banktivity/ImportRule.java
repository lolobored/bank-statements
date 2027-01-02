package org.lolobored.banktivitysync.model.banktivity;

/** A Banktivity import rule: a regex on the bank's description that applies a template. */
public record ImportRule(long id, String pattern, long templateId, String templateTitle) {}
