package org.lolobored.bankstatements.service.config;

import java.util.List;
import java.util.Set;
import org.lolobored.bankstatements.model.config.Bank;

/** Checks the banks configuration before anything is scraped. */
public interface ConfigValidationService {

  /**
   * Returns one human-readable problem per line, or an empty list when the configuration is usable.
   * Only enabled banks are checked. Banktivity is read (once) only when an enabled account sets
   * {@code banktivityAccount}.
   *
   * @param banks the parsed configuration
   * @param supportedBankNames bank names the application knows how to scrape
   */
  List<String> validate(List<Bank> banks, Set<String> supportedBankNames);
}
