package org.lolobored.banktivitysync.service.conversion;

import java.io.IOException;
import org.lolobored.banktivitysync.model.Statement;

public interface BankGenericConversionService {
  Statement convertTableToTransactions(
      String accountNumber, String accountType, String csvContentOrPath) throws IOException;
}
