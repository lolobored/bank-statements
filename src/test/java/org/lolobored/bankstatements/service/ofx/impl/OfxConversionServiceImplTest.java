package org.lolobored.bankstatements.service.ofx.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lolobored.bankstatements.model.Statement;
import org.lolobored.bankstatements.model.Transaction;

class OfxConversionServiceImplTest {

  private final OfxConversionServiceImpl service = new OfxConversionServiceImpl();

  @Test
  void referenceIsWrittenAsFitid() {
    String ofx = service.convertStatementsToOfx(List.of(statement("AT26010100001")));

    assertThat(ofx).contains("<FITID>AT26010100001\n").contains("<REFNUM>AT26010100001\n");
    assertThat(ofx).doesNotContain("<FTID>");
  }

  @Test
  void noFitidWithoutReference() {
    String ofx = service.convertStatementsToOfx(List.of(statement(null)));

    assertThat(ofx).doesNotContain("<FITID>").doesNotContain("<REFNUM>");
  }

  private static Statement statement(String reference) {
    Transaction tx = new Transaction();
    tx.setDate(LocalDate.of(2026, 1, 2));
    tx.setAmount(new BigDecimal("-12.50"));
    tx.setLabel("STARBUCKS");
    tx.setReference(reference);
    Statement statement = new Statement();
    statement.setAccountNumber("ACC1");
    statement.setCurrency("GBP");
    statement.setAccountType(Statement.DEBIT_ACCOUNT);
    statement.addTransaction(tx);
    return statement;
  }
}
