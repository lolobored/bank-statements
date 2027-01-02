package org.lolobored.banktivitysync.model.config;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.Data;

/** A website logged in to once, and what is wanted from it. */
@Data
public class Site {
  // its key in the config file
  private String name;
  // if set, credentials are fetched from this Bitwarden item instead of the fields below
  private String bitwarden;
  private String username;
  private String password;
  // used only in the case of Amex
  private String securityCode;
  // used only in the case of Metro
  private String securityPin;
  private String url;
  private Integer waitTime;
  // for manually downloaded revolut statements
  private String statementsDirectory;
  private Otp otp;
  private List<Account> accounts = new ArrayList<>();
  // yahoo only: Banktivity's symbol by ticker
  private Map<String, String> funds = new LinkedHashMap<>();

  /** How the SMS with a one-time password is recognised. */
  public record Otp(String sender, String keyword) {}

  public void setAccounts(List<Account> accounts) {
    this.accounts = accounts == null ? new ArrayList<>() : accounts;
  }

  public void setFunds(Map<String, String> funds) {
    this.funds = funds == null ? new LinkedHashMap<>() : funds;
  }
}
