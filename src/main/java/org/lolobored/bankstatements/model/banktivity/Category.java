package org.lolobored.bankstatements.model.banktivity;

/** A Banktivity category; {@code name} is the leaf name, {@code fullName} includes parents. */
public record Category(long id, String name, String fullName, String uniqueId) {}
