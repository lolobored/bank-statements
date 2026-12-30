package org.lolobored.bankstatements.model.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import org.lolobored.bankstatements.utils.AccountUtils;

@Data
// an older switch: duplicates are always checked now
@JsonIgnoreProperties("dedup")
public class Account {
  public static String DEBIT = "DEBIT";
  public static String CREDIT = "CREDIT";

  private String accountName;
  private String accountId;
  private String type;
  private String banktivitySuffix;
  // ISO 4217 currency code — overrides the hardcoded default in the conversion service
  private String currency;
  // duplicate detection: max days a re-downloaded transaction's date may differ (default: 5)
  private Integer dateTolerance;
  // duplicate detection: minimum Jaro-Winkler similarity for label match (default: 0.85)
  private Double descriptionSimilarity;
  // the account's name in Banktivity, where its transactions are created
  private String banktivityAccount;

  private void setAccountName(String accountName) {
    this.accountName = AccountUtils.getCleanedAccount(accountName);
  }
}
