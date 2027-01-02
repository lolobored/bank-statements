package org.lolobored.banktivitysync.model.config;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import lombok.Data;

@Data
public class Account {
  public static final String DEBIT = "DEBIT";
  public static final String CREDIT = "CREDIT";
  public static final String INVESTMENT = "INVESTMENT";

  // what the site itself calls the account: its number, or for OCBC its name on the dashboard
  private String id;
  // upper case
  private String type;
  // the account's name in Banktivity, where its transactions are created
  private String banktivityAccount;
  // INVESTMENT only: the name in Banktivity of the loan that finances the funds
  private String loanAccount;
  // INVESTMENT only: yyyy-MM-dd, nothing older is imported
  private String importFrom;
  // INVESTMENT only: Banktivity's symbol by the site's fund name
  private Map<String, String> funds = new LinkedHashMap<>();
  // ROYAL LONDON only: the same for its transactions, where funds have other names
  private Map<String, String> transactionFunds = new LinkedHashMap<>();
  // ISO 4217 currency code — overrides the hardcoded default in the conversion service
  private String currency;
  // duplicate detection: max days a re-downloaded transaction's date may differ (default: 5)
  private Integer dateTolerance;
  // duplicate detection: minimum Jaro-Winkler similarity for label match (default: 0.85)
  private Double descriptionSimilarity;

  public void setType(String type) {
    this.type = type == null ? null : type.toUpperCase(Locale.ROOT);
  }

  public void setFunds(Map<String, String> funds) {
    this.funds = funds == null ? new LinkedHashMap<>() : funds;
  }

  public void setTransactionFunds(Map<String, String> transactionFunds) {
    this.transactionFunds = transactionFunds == null ? new LinkedHashMap<>() : transactionFunds;
  }

  /** How the logs and problems name an investment account: its id may be its number. */
  public String describeInvestment() {
    return banktivityAccount != null
        ? "investment account [" + banktivityAccount + "]"
        : "an investment account with [" + String.join("], [", funds.keySet()) + "]";
  }

  /** Without a Banktivity account, only the prices of its funds are wanted. */
  public boolean importsTransactions() {
    return banktivityAccount != null;
  }
}
