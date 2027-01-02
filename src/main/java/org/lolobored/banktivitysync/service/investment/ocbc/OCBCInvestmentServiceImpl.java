package org.lolobored.banktivitysync.service.investment.ocbc;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.service.investment.InvestmentDownload;
import org.lolobored.banktivitysync.service.investment.InvestmentService;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCAccountsOverviewPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCWealthPage;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.stereotype.Service;

/** Reads OCBC's Wealth Portfolio. */
@Service
public class OCBCInvestmentServiceImpl implements InvestmentService {

  private static final String CURRENCY = "SGD";
  private static final Duration PAGE_WAIT = Duration.ofSeconds(40);

  /** The list always has the monthly interest, so this many days are never empty. */
  private static final int MIN_DAYS = 35;

  @Override
  public InvestmentDownload download(WebDriver driver, WebDriverWait wait, Account account)
      throws Exception {
    OCBCAccountsOverviewPage overview = new OCBCAccountsOverviewPage(driver, wait);
    overview.scrollToTop();
    overview.navigateToOverview();
    overview.openInvestmentAccount(AccountUtils.getCleanedAccount(account.getId()));

    // the bank's own wait is long enough to approve a login, far too long for a page
    OCBCWealthPage page = new OCBCWealthPage(driver, new WebDriverWait(driver, PAGE_WAIT));
    List<List<String>> holdings = page.readHoldings();
    LocalDate importFrom = LocalDate.parse(account.getImportFrom());
    LocalDate recent = LocalDate.now().minusDays(MIN_DAYS);
    List<List<String>> rows =
        page.readTransactions(importFrom.isBefore(recent) ? importFrom : recent);
    String currency = account.getCurrency() != null ? account.getCurrency() : CURRENCY;
    return toDownload(holdings, rows, account, importFrom, currency);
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
