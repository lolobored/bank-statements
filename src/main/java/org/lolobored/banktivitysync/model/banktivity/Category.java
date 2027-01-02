package org.lolobored.banktivitysync.model.banktivity;

/**
 * A Banktivity category; {@code name} is the leaf name, {@code fullName} includes parents.
 *
 * @param type "income" or "expense"; null when unknown
 */
public record Category(long id, String name, String fullName, String uniqueId, String type) {

  public Category(long id, String name, String fullName, String uniqueId) {
    this(id, name, fullName, uniqueId, null);
  }
}
