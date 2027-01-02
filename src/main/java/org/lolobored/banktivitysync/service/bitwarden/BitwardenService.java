package org.lolobored.banktivitysync.service.bitwarden;

import java.io.IOException;
import org.lolobored.banktivitysync.model.config.Bank;

public interface BitwardenService {
  void checkVaultAccess() throws IOException, InterruptedException;

  void resolveCredentials(Bank bank) throws IOException, InterruptedException;
}
