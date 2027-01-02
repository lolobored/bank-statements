package org.lolobored.banktivitysync.model.banktivity;

import java.util.List;

/**
 * A Banktivity transaction template, which an import rule applies.
 *
 * @param lineAccountIds unique ids of the template's lines: one category id for a simple template
 */
public record TransactionTemplate(long id, String title, List<String> lineAccountIds) {}
