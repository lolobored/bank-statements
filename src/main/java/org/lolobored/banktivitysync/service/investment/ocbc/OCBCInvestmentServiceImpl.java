package org.lolobored.banktivitysync.service.investment.ocbc;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentReading;
import org.lolobored.banktivitysync.service.investment.InvestmentService;
import org.lolobored.banktivitysync.service.prices.FundMatcher;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.prices.FundRow;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCAccountsOverviewPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCWealthPage;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.lolobored.banktivitysync.utils.Failures;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Reads OCBC's Wealth Portfolio. */
@Service
public class OCBCInvestmentServiceImpl implements InvestmentService {

  private static final Logger logger = LoggerFactory.getLogger(OCBCInvestmentServiceImpl.class);

  private static final String CURRENCY = "SGD";
  // "Last price (SGD)", and not "Last price change (%)" or "Last price date"
  private static final Pattern LAST_PRICE =
      Pattern.compile("(?iU)\\s*last\\s*price\\s*\\(\\s*([a-z]{3})\\s*\\)\\s*");
  private static final Duration PAGE_WAIT = Duration.ofSeconds(40);

  /** The list always has the monthly interest, so this many days are never empty. */
  private static final int MIN_DAYS = 35;

  @Override
  public InvestmentReading read(
      WebDriver driver,
      WebDriverWait wait,
      Account account,
      Wanted wanted,
      BooleanSupplier stopped,
      AtomicBoolean onDashboard)
      throws Exception {
    open(
        new OCBCAccountsOverviewPage(driver, wait),
        AccountUtils.getCleanedAccount(account.getId()),
        onDashboard);

    // the bank's own wait may be set far longer than a page of this portfolio should take
    OCBCWealthPage page = new OCBCWealthPage(driver, new WebDriverWait(driver, PAGE_WAIT));
    return read(page, account, wanted, LocalDate.now(), stopped);
  }

  /**
   * Right after the login the browser is on the Overview already, which may still be loading: going
   * to it again could replace the accounts while they are looked at.
   */
  static void open(OCBCAccountsOverviewPage overview, String account, AtomicBoolean onDashboard)
      throws Exception {
    if (onDashboard.get()) {
      overview.waitForInvestmentAccounts();
    } else {
      overview.scrollToTop();
      overview.navigateToOverview();
    }
    overview.openInvestmentAccount(account);
    onDashboard.set(false);
  }

  /**
   * The prices are read from the Holdings tab before the Transactions tab is opened, so that a
   * failure there loses none.
   */
  static InvestmentReading read(
      WealthSource page, Account account, Wanted wanted, LocalDate today, BooleanSupplier stopped)
      throws Exception {
    List<List<String>> holdings = page.readHoldings(wanted.prices());
    if (holdings.isEmpty()) throw new IOException("The Holdings tab shows no holding");
    List<FundPrice> prices = List.of();
    List<String> problems = new ArrayList<>();
    if (wanted.prices()) {
      prices = prices(holdings, account, today, problems);
      prices.forEach(p -> logger.info("  {} {}", p.fund(), p.price().toPlainString()));
    }
    if (!wanted.transactions() || !account.importsTransactions()) {
      return new InvestmentReading(prices, null, problems);
    }

    InvestmentDownload download = null;
    try {
      LocalDate importFrom = LocalDate.parse(account.getImportFrom());
      LocalDate recent = today.minusDays(MIN_DAYS);
      List<List<String>> rows =
          page.readTransactions(importFrom.isBefore(recent) ? importFrom : recent);
      download = toDownload(holdings, rows, account, importFrom, currency(account));
    } catch (InterruptedException e) {
      throw e;
    } catch (Exception e) {
      if (stopped.getAsBoolean()) throw e;
      List<String> ids = account.getId() == null ? List.of() : List.of(account.getId());
      logger.error(
          "The transactions of {} could not be read, nothing is imported for it",
          account.describeInvestment(),
          Failures.copy(e, ids));
      problems.add(
          "transactions of "
              + account.describeInvestment()
              + " could not be read: "
              + Failures.text(e, ids));
    }
    return new InvestmentReading(prices, download, problems);
  }

  private static String currency(Account account) {
    return account.getCurrency() != null ? account.getCurrency() : CURRENCY;
  }

  /**
   * The prices of the account's funds, in its currency. A fund whose price can't be told for sure
   * gets a problem instead.
   */
  private static List<FundPrice> prices(
      List<List<String>> holdings, Account account, LocalDate today, List<String> problems) {
    String currency = currency(account).toUpperCase(Locale.ROOT);
    List<FundRow> rows = new ArrayList<>();
    List<List<String>> foreign = new ArrayList<>();
    for (List<String> h : holdings) {
      Matcher label = LAST_PRICE.matcher(h.get(1));
      if (!label.matches()) continue;
      if (label.group(1).equalsIgnoreCase(currency)) {
        rows.add(new FundRow(h.get(0), FundMatcher.price(h.get(2))));
      } else {
        foreign.add(List.of(h.get(0), label.group(1).toUpperCase(Locale.ROOT)));
      }
    }

    Map<String, String> funds = new LinkedHashMap<>(account.getFunds());
    funds
        .keySet()
        .removeIf(fund -> {
          String name = FundMatcher.normalized(fund);
          List<FundRow> own =
              rows.stream().filter(r -> FundMatcher.normalized(r.name()).equals(name)).toList();
          long unreadable =
              own.stream().filter(r -> r.price() == null || r.price().signum() <= 0).count();
          if (unreadable > 0 && unreadable < own.size()) {
            problems.add(
                "fund ["
                    + fund
                    + "] has a price that can't be read beside one that can: none is taken");
            return true;
          }
          List<String> others =
              foreign.stream()
                  .filter(h -> FundMatcher.normalized(h.get(0)).equals(name))
                  .map(h -> h.get(1))
                  .distinct()
                  .toList();
          if (own.isEmpty() && !others.isEmpty()) {
            problems.add(
                "fund ["
                    + fund
                    + "] shows its last price in "
                    + String.join(", ", others)
                    + ", not in "
                    + currency);
            return true;
          }
          return false;
        });
    // without a price, they are only listed among the funds the page shows
    foreign.forEach(h -> rows.add(new FundRow(h.get(0), null)));
    FundMatcher.Result result = FundMatcher.match(funds, rows, today);
    problems.addAll(result.problems());
    return result.prices();
  }

  static InvestmentDownload toDownload(
      List<List<String>> holdings,
      List<List<String>> rows,
      Account account,
      LocalDate importFrom,
      String currency)
      throws IOException {
    List<WealthRow> parsed = new ArrayList<>();
    for (List<String> r : rows) {
      parsed.add(
          WealthRowParser.parse(
              r.get(0), r.get(1), r.get(2), r.get(3), r.get(4), r.get(5), r.get(6)));
    }
    WealthMapper.Result result =
        WealthMapper.map(parsed, account.getFunds(), account.getLoanAccount(), importFrom);

    BigDecimal cash = null;
    Map<String, BigDecimal> units = new LinkedHashMap<>();
    for (List<String> h : holdings) {
      String name = h.get(0);
      if (h.get(1).equals("Quantity")) {
        units.merge(name, WealthRowParser.number(h.get(2)), BigDecimal::add);
      } else if (name.startsWith("Current Account " + currency)
          && h.get(1).equals("Market value (" + currency + ")")) {
        BigDecimal amount = WealthRowParser.number(h.get(2));
        cash = cash == null ? amount : cash.add(amount);
      }
    }
    if (cash == null) throw new IOException("No " + currency + " cash on the Holdings tab");
    List<String> toReport =
        result.toReport().stream().map(s -> s.reason() + ": " + describe(s.row())).toList();
    return new InvestmentDownload(result.entries(), toReport, cash, units);
  }

  private static String describe(WealthRow row) {
    StringBuilder text = new StringBuilder(row.date() + " " + row.type());
    if (row.fund() != null) text.append(", ").append(row.fund());
    if (row.units() != null) text.append(", ").append(row.units().toPlainString()).append(" units");
    if (row.amount() != null) text.append(", ").append(row.amount().toPlainString());
    return text.append(", ").append(row.reference()).toString();
  }
}
