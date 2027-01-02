package org.lolobored.banktivitysync.service.sites;

import java.util.List;
import org.springframework.boot.ApplicationArguments;

/** What a run is limited to. */
public enum Only {
  EVERYTHING,
  PRICES,
  TRANSACTIONS;

  /**
   * The value of the --only option, or everything without it.
   *
   * @throws IllegalArgumentException with the message to show, for any other value than the two
   */
  public static Only of(ApplicationArguments args) {
    if (!args.containsOption("only")) return EVERYTHING;
    List<String> values = args.getOptionValues("only");
    if (values.equals(List.of("prices"))) return PRICES;
    if (values.equals(List.of("transactions"))) return TRANSACTIONS;
    throw new IllegalArgumentException(
        "Use either --only=prices or --only=transactions, or leave it out for both");
  }
}
