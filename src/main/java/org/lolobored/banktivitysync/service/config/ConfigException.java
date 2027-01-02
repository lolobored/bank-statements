package org.lolobored.banktivitysync.service.config;

import java.util.List;

/** The config file can't be read as a configuration. */
public class ConfigException extends Exception {

  private final List<String> problems;

  public ConfigException(List<String> problems) {
    super(String.join("\n", problems));
    this.problems = List.copyOf(problems);
  }

  /** One human-readable problem per line. */
  public List<String> problems() {
    return problems;
  }
}
