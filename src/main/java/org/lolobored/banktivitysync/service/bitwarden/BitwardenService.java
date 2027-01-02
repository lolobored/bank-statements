package org.lolobored.banktivitysync.service.bitwarden;

import java.io.IOException;
import org.lolobored.banktivitysync.model.config.Site;

public interface BitwardenService {
  void checkVaultAccess() throws IOException, InterruptedException;

  void resolveCredentials(Site site) throws IOException, InterruptedException;
}
