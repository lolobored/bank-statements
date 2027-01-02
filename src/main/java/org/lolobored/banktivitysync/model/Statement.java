package org.lolobored.banktivitysync.model;

import java.util.ArrayList;
import java.util.List;
import lombok.Data;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;

@Data
public class Statement {

  public static String DEBIT_ACCOUNT = "DEBIT";
  public static String CREDIT_CARD = "CREDIT CARD";

  private String accountNumber;
  private String currency;
  private String accountType;

  /** Only on an investment account's statement as it was downloaded. */
  private InvestmentDownload investment;

  private List<Transaction> transactions = new ArrayList<>();

  public void addTransaction(Transaction transaction) {
    transactions.add(transaction);
  }
}
