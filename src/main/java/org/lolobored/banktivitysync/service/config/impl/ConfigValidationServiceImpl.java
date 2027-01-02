package org.lolobored.banktivitysync.service.config.impl;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.lolobored.banktivitysync.model.banktivity.Security;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.KnownSite;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.banktivity.BanktivityException;
import org.lolobored.banktivitysync.service.banktivity.BanktivityService;
import org.lolobored.banktivitysync.service.config.ConfigValidationService;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.springframework.stereotype.Service;

@Service
public class ConfigValidationServiceImpl implements ConfigValidationService {

  private static final Set<String> TYPES =
      Set.of(Account.DEBIT, Account.CREDIT, Account.INVESTMENT);

  private final BanktivityService banktivityService;

  public ConfigValidationServiceImpl(BanktivityService banktivityService) {
    this.banktivityService = banktivityService;
  }

  /** A Banktivity account the config names, checked against Banktivity at the end. */
  private record WantedAccount(String name, String where, String field) {}

  /** A symbol the config names, checked against Banktivity at the end. */
  private record WantedSymbol(String symbol, String fund, String where) {}

  /** What was found in the sites checked so far. */
  private static class Found {
    final List<String> problems = new ArrayList<>();
    final Set<String> ids = new HashSet<>();
    final List<WantedAccount> accounts = new ArrayList<>();
    final List<WantedSymbol> symbols = new ArrayList<>();
  }

  @Override
  public List<String> validate(List<Site> sites) {
    Found found = new Found();
    sites.forEach(site -> checkSite(site, found));
    if (!found.accounts.isEmpty()) {
      checkBanktivityAccounts(found.accounts, found.problems);
    }
    if (!found.symbols.isEmpty()) {
      checkSymbols(found.symbols, found.problems);
    }
    return found.problems;
  }

  private static void checkSite(Site site, Found found) {
    // this site's ids as they are compared with what its website shows
    Set<String> cleanedIds = new HashSet<>();
    String where = "Site [" + site.getName() + "]";
    Optional<KnownSite> known = KnownSite.find(site.getName());
    if (known.isEmpty()) {
      found.problems.add(
          where
              + ": unknown site. Supported sites: "
              + Arrays.stream(KnownSite.values())
                  .map(KnownSite::key)
                  .collect(Collectors.toCollection(TreeSet::new))
              + ". Set \"enabled\": false to keep it in the file without running it.");
      return;
    }
    KnownSite kind = known.get();
    if (kind.hasLogin()
        && isBlank(site.getBitwarden())
        && (isBlank(site.getUsername()) || isBlank(site.getPassword()))) {
      found.problems.add(where + ": \"bitwarden\" is required (or \"username\" and \"password\").");
    }
    if (kind == KnownSite.REVOLUT && isBlank(site.getStatementsDirectory())) {
      found.problems.add(
          where
              + ": \"statementsDirectory\" is required (the folder where Revolut CSVs are"
              + " downloaded).");
    }
    if (site.getAccounts().isEmpty() && site.getFunds().isEmpty()) {
      found.problems.add(where + ": nothing to do, as it has no account and no fund.");
    }

    if (kind == KnownSite.YAHOO) {
      if (!site.getAccounts().isEmpty()) {
        found.problems.add(where + ": \"accounts\" isn't used: list the tickers in \"funds\".");
      }
      checkFunds(site.getFunds(), "funds", where, found);
      return;
    }
    if (!site.getFunds().isEmpty()) {
      found.problems.add(where + ": \"funds\" belongs in an account, except for yahoo.");
    }
    site.getAccounts().forEach(account -> checkAccount(kind, account, where, cleanedIds, found));
  }

  private static void checkAccount(
      KnownSite site, Account account, String siteWhere, Set<String> cleanedIds, Found found) {
    List<String> problems = found.problems;
    if (isBlank(account.getId())) {
      problems.add(siteWhere + ": an account has no \"id\".");
      return;
    }
    String where = siteWhere + ", account [" + account.getId() + "]";

    // statements are matched to their settings by id alone, whichever site they come from
    boolean listedTwice = !found.ids.add(account.getId());
    // and a website is searched for an account whatever its spaces, hyphens and case
    listedTwice |= !cleanedIds.add(AccountUtils.getCleanedAccount(account.getId()));
    if (listedTwice) {
      problems.add(where + ": listed twice (same \"id\").");
    }

    String type = account.getType();
    if (type != null && !TYPES.contains(type)) {
      problems.add(where + ": \"type\" must be debit, credit or investment, not \"" + type + "\".");
    }
    if (site == KnownSite.OCBC && type == null) {
      problems.add(where + ": \"type\" (debit, credit or investment) is required for OCBC.");
    }

    if (account.getCurrency() != null) {
      try {
        Currency.getInstance(account.getCurrency());
      } catch (IllegalArgumentException e) {
        problems.add(
            where
                + ": \"currency\" \""
                + account.getCurrency()
                + "\" is not an ISO 4217 code (e.g. EUR, SGD).");
      }
    }
    if (account.getDateTolerance() != null && account.getDateTolerance() < 0) {
      problems.add(where + ": \"dateTolerance\" must be 0 or more.");
    }
    Double similarity = account.getDescriptionSimilarity();
    if (similarity != null && (similarity <= 0 || similarity > 1)) {
      problems.add(where + ": \"descriptionSimilarity\" must be above 0 and at most 1.");
    }

    // nothing else about such an account matters
    if (Account.INVESTMENT.equals(type) && !site.hasInvestments()) {
      problems.add(
          where
              + ": investment accounts are only supported for "
              + Arrays.stream(KnownSite.values())
                  .filter(KnownSite::hasInvestments)
                  .map(KnownSite::key)
                  .collect(Collectors.joining(", "))
              + ".");
      return;
    }

    if (site.hasPolicies()) {
      // only what Banktivity doesn't have is created, and there is no loan
      String only = "an OCBC investment account";
      checkUnused(account.getImportFrom(), "importFrom", only, where, problems);
      checkUnused(account.getLoanAccount(), "loanAccount", only, where, problems);
    } else if (!Account.INVESTMENT.equals(type) || !account.importsTransactions()) {
      // either would do nothing, and may mean that "banktivityAccount" was forgotten
      String only = "an investment account with a \"banktivityAccount\"";
      checkUnused(account.getImportFrom(), "importFrom", only, where, problems);
      checkUnused(account.getLoanAccount(), "loanAccount", only, where, problems);
    }

    checkFunds(account.getFunds(), "funds", where, found);
    checkTransactionFunds(site, account, siteWhere, found);
    if (Account.INVESTMENT.equals(type)) {
      if (account.getFunds().isEmpty()) {
        problems.add(
            where
                + ": \"funds\" is required for an investment account (Banktivity's symbol for each"
                + " fund name on the website).");
      }
      if (account.importsTransactions() && !site.hasPolicies()) {
        checkImportedInvestment(account, where, found);
      }
    } else {
      if (site.hasPolicies() && account.importsTransactions()) {
        // without the policy's number
        problems.add(
            siteWhere
                + ": the policy with \"banktivityAccount\" \""
                + account.getBanktivityAccount()
                + "\" needs \"type\": \"investment\".");
      } else if (!account.getFunds().isEmpty()) {
        problems.add(where + ": \"funds\" needs \"type\": \"investment\".");
      }
      if (!account.importsTransactions()) {
        problems.add(
            where
                + ": \"banktivityAccount\" is required (the account's name in Banktivity, where its"
                + " transactions are created).");
      }
    }
    if (account.importsTransactions()) {
      found.accounts.add(
          new WantedAccount(account.getBanktivityAccount(), where, "banktivityAccount"));
    }
  }

  private static void checkUnused(
      String value, String field, String appliesTo, String where, List<String> problems) {
    if (value != null) {
      problems.add(where + ": \"" + field + "\" only applies to " + appliesTo + ".");
    }
  }

  private static void checkImportedInvestment(Account account, String where, Found found) {
    if (isBlank(account.getLoanAccount())) {
      found.problems.add(
          where
              + ": \"loanAccount\" is required to import an investment account (the loan's name in"
              + " Banktivity).");
    } else {
      found.accounts.add(new WantedAccount(account.getLoanAccount(), where, "loanAccount"));
    }
    // required, as older dividends may already be in Banktivity in another account
    if (isBlank(account.getImportFrom())) {
      found.problems.add(
          where + ": \"importFrom\" is required to import an investment account (yyyy-MM-dd).");
      return;
    }
    try {
      LocalDate.parse(account.getImportFrom());
    } catch (DateTimeParseException e) {
      found.problems.add(
          where + ": \"importFrom\" \"" + account.getImportFrom() + "\" must be yyyy-MM-dd.");
    }
  }

  /** Without the policy's number in its problems. */
  private static void checkTransactionFunds(
      KnownSite site, Account account, String siteWhere, Found found) {
    boolean used = site == KnownSite.ROYAL_LONDON && account.importsTransactions();
    if (!used && !account.getTransactionFunds().isEmpty()) {
      found.problems.add(
          siteWhere
              + ": \"transactionFunds\" only applies to a royal london policy with a"
              + " \"banktivityAccount\".");
      return;
    }
    if (!used || !Account.INVESTMENT.equals(account.getType())) return;
    if (account.getTransactionFunds().isEmpty()) {
      found.problems.add(
          siteWhere
              + ": the policy with \"banktivityAccount\" \""
              + account.getBanktivityAccount()
              + "\" needs \"transactionFunds\" (Banktivity's symbol for each fund name on the"
              + " site's Transactions tab).");
    }
    checkFunds(account.getTransactionFunds(), "transactionFunds", siteWhere, found);
  }

  private static void checkFunds(
      java.util.Map<String, String> funds, String field, String where, Found found) {
    funds.forEach((fund, symbol) -> {
      if (isBlank(fund) || isBlank(symbol)) {
        found.problems.add(where + ": \"" + field + "\" has an empty name or symbol.");
      } else {
        found.symbols.add(new WantedSymbol(symbol, fund, where));
      }
    });
  }

  private void checkBanktivityAccounts(List<WantedAccount> wanted, List<String> problems) {
    Set<String> existing;
    try {
      existing = banktivityService.accountNames();
    } catch (BanktivityException e) {
      unreadable(e, problems);
      return;
    }
    for (WantedAccount w : wanted) {
      if (!existing.contains(w.name())) {
        problems.add(
            w.where()
                + ": \""
                + w.field()
                + "\" \""
                + w.name()
                + "\" does not exist in Banktivity. Banktivity accounts: "
                + new TreeSet<>(existing));
      }
    }
  }

  private void checkSymbols(List<WantedSymbol> wanted, List<String> problems) {
    // banktivity-cli finds a symbol whatever its case
    Set<String> existing = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    try {
      banktivityService.securities().stream()
          .map(Security::symbol)
          .filter(symbol -> !isBlank(symbol))
          .forEach(existing::add);
    } catch (BanktivityException e) {
      unreadable(e, problems);
      return;
    }
    for (WantedSymbol w : wanted) {
      if (!existing.contains(w.symbol())) {
        problems.add(
            w.where()
                + ": symbol \""
                + w.symbol()
                + "\" of fund \""
                + w.fund()
                + "\" does not exist in Banktivity. Banktivity symbols: "
                + existing);
      }
    }
  }

  private static void unreadable(BanktivityException e, List<String> problems) {
    String problem =
        "Banktivity could not be read: "
            + e.getMessage()
            + ". Check that banktivity-cli is installed (or pass --banktivity-cli) and that macOS"
            + " lets this process read Banktivity's vault.";
    if (!problems.contains(problem)) problems.add(problem);
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}
