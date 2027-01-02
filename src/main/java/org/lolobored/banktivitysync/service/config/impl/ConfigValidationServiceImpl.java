package org.lolobored.banktivitysync.service.config.impl;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Bank;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.springframework.stereotype.Service;

@Service
public class ConfigValidationServiceImpl implements ConfigValidationService {

  private static final String OCBC = "ocbc";
  private static final String REVOLUT = "revolut";
  private static final Set<String> TYPES =
      Set.of(Account.DEBIT, Account.CREDIT, Account.INVESTMENT);

  private final BanktivityService banktivityService;

  public ConfigValidationServiceImpl(BanktivityService banktivityService) {
    this.banktivityService = banktivityService;
  }

  @Override
  public List<String> validate(List<Bank> banks, Set<String> supportedBankNames) {
    List<String> problems = new ArrayList<>();
    Set<String> accountKeys = new HashSet<>();
    // Banktivity account → where it is used and in which field, checked against Banktivity at the
    // end
    List<String[]> banktivityAccounts = new ArrayList<>();

    for (Bank bank : banks) {
      if (!bank.isEnabled()) continue;
      String bankName = bank.getName();
      if (bankName == null || bankName.isBlank()) {
        problems.add(
            "A bank has no \"name\". Supported banks: " + new TreeSet<>(supportedBankNames));
        continue;
      }
      String where = "Bank [" + bankName + "]";
      if (!supportedBankNames.contains(bankName)) {
        problems.add(
            where
                + ": unknown bank name. Supported banks: "
                + new TreeSet<>(supportedBankNames)
                + ". Set \"enabled\": false to keep it in the file without running it.");
      }
      if (REVOLUT.equals(bankName) && isBlank(bank.getStatementsDirectory())) {
        problems.add(
            where
                + ": \"statementsDirectory\" is required (the folder where Revolut CSVs are"
                + " downloaded).");
      }
      if (bank.getAccounts() == null) {
        problems.add(where + ": \"accounts\" is missing. Use [] if the bank has none to list.");
        continue;
      }

      for (Account account : bank.getAccounts()) {
        if (isBlank(account.getAccountId())) {
          problems.add(where + ": an account has no \"accountId\".");
          continue;
        }
        String acc = where + ", account [" + account.getAccountId() + "]";

        String key =
            account.getAccountId()
                + (account.getBanktivitySuffix() != null
                    ? "-" + account.getBanktivitySuffix()
                    : "");
        if (!accountKeys.add(key)) {
          problems.add(acc + ": listed twice (same accountId and banktivitySuffix).");
        }

        String type = account.getType();
        if (type != null && !TYPES.contains(type)) {
          problems.add(
              acc + ": \"type\" must be DEBIT, CREDIT or INVESTMENT, not \"" + type + "\".");
        }
        if (Account.INVESTMENT.equals(type)) {
          checkInvestment(bankName, account, acc, problems);
          if (!isBlank(account.getLoanAccount())) {
            banktivityAccounts.add(new String[] {account.getLoanAccount(), acc, "loanAccount"});
          }
        }
        if (OCBC.equals(bankName)) {
          if (isBlank(account.getAccountName())) {
            problems.add(
                acc
                    + ": \"accountName\" is required for OCBC (the account's name on the OCBC"
                    + " website).");
          }
          if (type == null) {
            problems.add(acc + ": \"type\" (DEBIT, CREDIT or INVESTMENT) is required for OCBC.");
          }
        }

        if (account.getCurrency() != null) {
          try {
            Currency.getInstance(account.getCurrency());
          } catch (IllegalArgumentException e) {
            problems.add(
                acc
                    + ": \"currency\" \""
                    + account.getCurrency()
                    + "\" is not an ISO 4217 code (e.g. EUR, SGD).");
          }
        }
        if (account.getDateTolerance() != null && account.getDateTolerance() < 0) {
          problems.add(acc + ": \"dateTolerance\" must be 0 or more.");
        }
        Double similarity = account.getDescriptionSimilarity();
        if (similarity != null && (similarity <= 0 || similarity > 1)) {
          problems.add(acc + ": \"descriptionSimilarity\" must be above 0 and at most 1.");
        }

        if (isBlank(account.getBanktivityAccount())) {
          problems.add(
              acc
                  + ": \"banktivityAccount\" is required (the account's name in Banktivity, where"
                  + " its transactions are created).");
        } else {
          banktivityAccounts.add(
              new String[] {account.getBanktivityAccount(), acc, "banktivityAccount"});
        }
      }
    }

    if (!banktivityAccounts.isEmpty()) {
      checkBanktivityAccounts(banktivityAccounts, problems);
    }
    return problems;
  }

  private static void checkInvestment(
      String bankName, Account account, String acc, List<String> problems) {
    if (!OCBC.equals(bankName)) {
      problems.add(acc + ": \"type\" INVESTMENT is only supported for OCBC.");
    }
    if (account.getFunds() == null || account.getFunds().isEmpty()) {
      problems.add(
          acc
              + ": \"funds\" is required for INVESTMENT (Banktivity's symbol for each fund name on"
              + " the OCBC website).");
    } else {
      account
          .getFunds()
          .forEach((fund, symbol) -> {
            if (isBlank(fund) || isBlank(symbol)) {
              problems.add(acc + ": \"funds\" has an empty name or symbol.");
            }
          });
    }
    if (isBlank(account.getLoanAccount())) {
      problems.add(
          acc + ": \"loanAccount\" is required for INVESTMENT (the loan's name in Banktivity).");
    }
    // required, as older dividends may already be in Banktivity in another account
    if (isBlank(account.getImportFrom())) {
      problems.add(acc + ": \"importFrom\" is required for INVESTMENT (yyyy-MM-dd).");
      return;
    }
    try {
      LocalDate.parse(account.getImportFrom());
    } catch (DateTimeParseException e) {
      problems.add(
          acc + ": \"importFrom\" \"" + account.getImportFrom() + "\" must be yyyy-MM-dd.");
    }
  }

  private void checkBanktivityAccounts(List<String[]> wanted, List<String> problems) {
    Set<String> existing;
    try {
      existing = banktivityService.accountNames();
    } catch (BanktivityException e) {
      problems.add(
          "Banktivity could not be read: "
              + e.getMessage()
              + ". Check that banktivity-cli is installed (or pass --banktivity-cli) and that"
              + " macOS lets this process read Banktivity's vault.");
      return;
    }
    for (String[] w : wanted) {
      if (!existing.contains(w[0])) {
        problems.add(
            w[1]
                + ": \""
                + w[2]
                + "\" \""
                + w[0]
                + "\" does not exist in Banktivity. Banktivity accounts: "
                + new TreeSet<>(existing));
      }
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
