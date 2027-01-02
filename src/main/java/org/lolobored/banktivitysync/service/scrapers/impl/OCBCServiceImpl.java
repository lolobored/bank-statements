package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.apache.commons.io.FileUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.conversion.OCBCCSVConversionService;
import org.lolobored.banktivitysync.service.conversion.OCBCCreditCSVConversionService;
import org.lolobored.banktivitysync.service.investment.InvestmentPlanner;
import org.lolobored.banktivitysync.service.investment.InvestmentReading;
import org.lolobored.banktivitysync.service.investment.InvestmentService;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.lolobored.banktivitysync.service.scrapers.OCBCService;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCAccountsOverviewPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCCreditTransactionsPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCDebitTransactionsPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCLoginPage;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.lolobored.banktivitysync.utils.Failures;
import org.lolobored.banktivitysync.utils.FileUtility;
import org.lolobored.banktivitysync.utils.Screenshots;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Service;

@Service
public class OCBCServiceImpl implements OCBCService {

  private static final Logger logger = LoggerFactory.getLogger(OCBCServiceImpl.class);

  private static final String CURRENCY = "SGD";

  @Autowired private InvestmentService ocbcInvestmentService;
  @Autowired private OCBCCSVConversionService ocbccsvConversionService;
  @Autowired private OCBCCreditCSVConversionService ocbcCreditCSVConversionService;
  @Autowired private OpenBrowsers openBrowsers;
  @Autowired private ApplicationArguments arguments;

  /** What can be read once logged in. Each part may fail without the others. */
  interface Parts {
    /** The statements of the debit and credit accounts. */
    List<Statement> cash() throws Exception;

    InvestmentReading investment(Account account) throws Exception;
  }

  /** Says which debit or credit account failed, by its name in Banktivity. */
  private static final class CashAccountException extends Exception {
    private final String account;
    private final Exception failure;

    private CashAccountException(Account account, Exception failure) {
      super(failure);
      this.account = account.getBanktivityAccount();
      this.failure = failure;
    }
  }

  @Override
  public SiteResult download(WebDriver webDriver, Site site, Path downloadDir, Wanted wanted)
      throws Exception {
    WebDriverWait wait = new WebDriverWait(webDriver, Duration.ofSeconds(site.getWaitTime()));

    OCBCLoginPage loginPage = new OCBCLoginPage(webDriver, wait);
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    // Ctrl-C closes the browsers without interrupting this thread
    BooleanSupplier stopped =
        () -> openBrowsers.isClosing() || Thread.currentThread().isInterrupted();
    AtomicBoolean onDashboard = new AtomicBoolean(true);

    return collect(
        site,
        wanted,
        new Parts() {
          @Override
          public List<Statement> cash() throws Exception {
            try {
              return cashStatements(webDriver, wait, site, downloadDir.toFile(), onDashboard);
            } catch (Exception e) {
              // the investment accounts are read next, so the failing page has to be kept now
              if (!stopped.getAsBoolean()) {
                Screenshots.save(webDriver, site.getName(), Screenshots.directory(arguments));
              }
              throw e;
            }
          }

          @Override
          public InvestmentReading investment(Account account) throws Exception {
            return ocbcInvestmentService.read(
                webDriver, wait, account, wanted, stopped, onDashboard);
          }
        },
        stopped);
  }

  /**
   * Reads what is wanted, going on after a part that fails.
   *
   * @param stopped whether the run is being stopped: a failure is then no problem of the part
   * @throws Exception when stopped, or when a part failed and nothing at all was read
   */
  static SiteResult collect(Site site, Wanted wanted, Parts parts, BooleanSupplier stopped)
      throws Exception {
    List<String> ids =
        site.getAccounts().stream().map(Account::getId).filter(Objects::nonNull).toList();
    List<Statement> statements = new ArrayList<>();
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    Exception failure = null;
    boolean somethingRead = false;

    if (wanted.transactions()) {
      try {
        statements.addAll(parts.cash());
        somethingRead = !statements.isEmpty();
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        if (stopped.getAsBoolean()) throw e;
        String what = "debit and credit accounts could not be read";
        Exception cause = e;
        if (e instanceof CashAccountException cash) {
          // not part of the text that is cleaned: this name may hold the id too
          what += ", failing at [" + cash.account + "]";
          cause = cash.failure;
        }
        failure = Failures.copy(cause, ids);
        logger.error("The {}", what, failure);
        problems.add(what + ": " + Failures.text(cause, ids));
      }
    }

    for (Account account : site.getAccounts()) {
      if (!Account.INVESTMENT.equals(account.getType())) continue;
      boolean transactions = wanted.transactions() && account.importsTransactions();
      if (!transactions && !(wanted.prices() && !account.getFunds().isEmpty())) continue;
      try {
        InvestmentReading reading = parts.investment(account);
        prices.addAll(reading.prices());
        problems.addAll(reading.problems());
        if (reading.download() != null) {
          statements.add(
              InvestmentPlanner.toStatement(account.getId(), CURRENCY, reading.download()));
        }
        // when only prices were wanted, the holdings were read even if no fund was found on them
        somethingRead |= !transactions || reading.download() != null || !reading.prices().isEmpty();
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        if (stopped.getAsBoolean()) throw e;
        Exception copy = Failures.copy(e, ids);
        logger.error(
            "Could not read {}, nothing is imported for it", account.describeInvestment(), copy);
        problems.add(account.describeInvestment() + " could not be read: " + Failures.text(e, ids));
        if (failure == null) failure = copy;
      }
    }

    if (!somethingRead && !problems.isEmpty()) {
      throw new IOException(String.join("; ", problems), failure);
    }
    return new SiteResult(statements, prices, problems);
  }

  List<Statement> cashStatements(
      WebDriver webDriver, WebDriverWait wait, Site site, File downloads, AtomicBoolean onDashboard)
      throws Exception {
    List<Statement> statements = new ArrayList<>();
    OCBCAccountsOverviewPage overviewPage = new OCBCAccountsOverviewPage(webDriver, wait);
    OCBCDebitTransactionsPage debitPage = new OCBCDebitTransactionsPage(webDriver, wait);
    OCBCCreditTransactionsPage creditPage = new OCBCCreditTransactionsPage(webDriver, wait);

    for (Account account : site.getAccounts()) {
      if (!Account.DEBIT.equals(account.getType())) continue;
      try {
        FileUtils.deleteDirectory(downloads);
        downloads.mkdirs();

        overviewPage.openDebitAccount(AccountUtils.getCleanedAccount(account.getId()));
        onDashboard.set(false);
        debitPage.downloadCsv();
        String csv = FileUtility.readDownloadedFile(downloads, site.getWaitTime());
        statements.add(
            ocbccsvConversionService.convertTableToTransactions(
                account.getId(), Statement.DEBIT_ACCOUNT, csv));
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        throw new CashAccountException(account, e);
      }
    }

    for (Account account : site.getAccounts()) {
      if (!Account.CREDIT.equals(account.getType())) continue;
      try {
        FileUtils.deleteDirectory(downloads);
        downloads.mkdirs();

        overviewPage.scrollToTop();
        overviewPage.navigateToOverview();
        overviewPage.openCreditAccount(AccountUtils.getCleanedAccount(account.getId()));
        onDashboard.set(false);
        creditPage.downloadCsv();
        String csv = FileUtility.readDownloadedFile(downloads, site.getWaitTime());
        statements.add(
            ocbcCreditCSVConversionService.convertTableToTransactions(
                account.getId(), Statement.CREDIT_CARD, csv));
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        throw new CashAccountException(account, e);
      }
    }

    return statements;
  }
}
