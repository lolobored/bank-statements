package org.lolobored.banktivitysync.service.investment.policy;

import java.util.List;

/**
 * What the table of a policy's transactions gives.
 *
 * @param toCheck rows of an unknown type, one text each
 * @param problems what couldn't be read. Neither shows the policy's number
 */
public record PolicyTransactions(
    List<PolicyTrade> trades, List<String> toCheck, List<String> problems) {}
