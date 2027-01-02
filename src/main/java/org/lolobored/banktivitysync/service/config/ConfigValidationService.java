package org.lolobored.banktivitysync.service.config;

import java.util.List;
import org.lolobored.banktivitysync.model.config.Site;

/** Checks the configuration before anything is scraped. */
public interface ConfigValidationService {

  /**
   * Returns one human-readable problem per line, or an empty list when the configuration is usable.
   * Banktivity is read only for what the configuration names in it: its accounts once, its
   * securities once and only if a fund is configured.
   *
   * @param sites the sites of the configuration, as {@link ConfigReader} returns them
   */
  List<String> validate(List<Site> sites);
}
