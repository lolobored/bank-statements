package org.lolobored.banktivitysync.service.banktivity;

public class BanktivityException extends RuntimeException {
  public BanktivityException(String message) {
    super(message);
  }

  public BanktivityException(String message, Throwable cause) {
    super(message, cause);
  }
}
