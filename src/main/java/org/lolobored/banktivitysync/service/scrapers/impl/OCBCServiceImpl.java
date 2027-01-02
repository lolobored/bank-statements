package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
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

  @Override
  public SiteResult download(WebDriver webDriver, Site site, Path downloadDir, Wanted wanted)
      throws Exception {
    WebDriverWait wait = new WebDriverWait(webDriver, Duration.ofSeconds(site.getWaitTime()));

    OCBCLoginPage loginPage = new OCBCLoginPage(webDriver, wait);
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    return collect(
        site,
        wanted,
        new Parts() {
          @Override
          public List<Statement> cash() throws Exception {
            try {
              return cashStatements(webDriver, wait, site, downloadDir.toFile());
            } catch (Exception e) {
              // the investment accounts are read next, so the failing page has to be kept now
              if (!openBrowsers.isClosing() && !Thread.currentThread().isInterrupted()) {
                Screenshots.save(webDriver, site.getName(), Screenshots.directory(arguments));
              }
              throw e;
            }
          }

          @Override
          public InvestmentReading investment(Account account) throws Exception {
            return ocbcInvestmentService.read(webDriver, wait, account, wanted);
          }
        });
  }

  /**
   * Reads what is wanted, going on after a part that fails.
   *
   * @throws Exception when interrupted, or when a part failed and nothing at all was read
   */
  static SiteResult collect(Site site, Wanted wanted, Parts parts) throws Exception {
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
        // Selenium reports an interrupted wait as a failure of its own
        if (Thread.currentThread().isInterrupted()) throw e;
        logger.error("The debit and credit accounts could not be read", e);
        problems.add(message(e));
        failure = e;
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
        if (Thread.currentThread().isInterrupted()) throw e;
        logger.error(
            "Investment account [{}] could not be read, nothing is imported for it",
            account.getId(),
            e);
        String name =
            account.importsTransactions()
                ? "investment account [" + account.getBanktivityAccount() + "]"
                : "an investment account";
        problems.add(name + " could not be read: " + message(e));
        if (failure == null) failure = e;
      }
    }

    if (!somethingRead && !problems.isEmpty()) {
      if (failure != null && problems.size() == 1) throw failure;
      throw new IOException(String.join("; ", problems), failure);
    }
    return new SiteResult(statements, prices, problems);
  }

  private static String message(Exception e) {
    return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
  }

  private List<Statement> cashStatements(
      WebDriver webDriver, WebDriverWait wait, Site site, File downloads) throws Exception {
    List<Statement> statements = new ArrayList<>();
    OCBCAccountsOverviewPage overviewPage = new OCBCAccountsOverviewPage(webDriver, wait);
    OCBCDebitTransactionsPage debitPage = new OCBCDebitTransactionsPage(webDriver, wait);
    OCBCCreditTransactionsPage creditPage = new OCBCCreditTransactionsPage(webDriver, wait);

    for (Account account : site.getAccounts()) {
      if (Account.DEBIT.equals(account.getType())) {
        FileUtils.deleteDirectory(downloads);
        downloads.mkdirs();

        overviewPage.openDebitAccount(AccountUtils.getCleanedAccount(account.getId()));
        debitPage.downloadCsv();
        String csv = FileUtility.readDownloadedFile(downloads, site.getWaitTime());
        statements.add(
            ocbccsvConversionService.convertTableToTransactions(
                account.getId(), Statement.DEBIT_ACCOUNT, csv));
      }
    }

    for (Account account : site.getAccounts()) {
      if (Account.CREDIT.equals(account.getType())) {
        FileUtils.deleteDirectory(downloads);
        downloads.mkdirs();

        overviewPage.scrollToTop();
        overviewPage.navigateToOverview();
        overviewPage.openCreditAccount(AccountUtils.getCleanedAccount(account.getId()));
        creditPage.downloadCsv();
        String csv = FileUtility.readDownloadedFile(downloads, site.getWaitTime());
        statements.add(
            ocbcCreditCSVConversionService.convertTableToTransactions(
                account.getId(), Statement.CREDIT_CARD, csv));
      }
    }

    return statements;
  }
}
