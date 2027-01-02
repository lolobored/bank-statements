package org.lolobored.banktivitysync.service.scrapers.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;

class CreditMutServiceImplTest {

  private static Transaction on(LocalDate date) {
    Transaction transaction = new Transaction();
    transaction.setDate(date);
    transaction.setLabel("COTIS");
    transaction.setAmount(new BigDecimal("12.00"));
    transaction.setType(Transaction.DEBIT_TYPE);
    return transaction;
  }

  @Test
  void leavesOutWhatIsOlderThan60Days() {
    LocalDate today = LocalDate.of(2026, 3, 2);
    Statement statement = new Statement();
    statement.setAccountNumber("00000000001");
    statement.setAccountType(Statement.DEBIT_ACCOUNT);
    statement.setCurrency("EUR");
    statement.addTransaction(on(LocalDate.of(2025, 12, 31)));
    statement.addTransaction(on(LocalDate.of(2026, 1, 1)));
    statement.addTransaction(on(LocalDate.of(2026, 3, 3)));

    Statement recent = CreditMutServiceImpl.recent(statement, today);

    assertThat(recent.getTransactions())
        .extracting(Transaction::getDate)
        .containsExactly(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 3));
    assertThat(recent.getAccountNumber()).isEqualTo("00000000001");
    assertThat(recent.getAccountType()).isEqualTo(Statement.DEBIT_ACCOUNT);
    assertThat(recent.getCurrency()).isEqualTo("EUR");
  }
}
