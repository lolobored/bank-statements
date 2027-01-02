package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.io.FileUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Account;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.conversion.OCBCCSVConversionService;
import org.lolobored.banktivitysync.service.conversion.OCBCCreditCSVConversionService;
import org.lolobored.banktivitysync.service.investment.InvestmentPlanner;
import org.lolobored.banktivitysync.service.investment.InvestmentService;
import org.lolobored.banktivitysync.service.scrapers.OCBCService;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCAccountsOverviewPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCCreditTransactionsPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCDebitTransactionsPage;
import org.lolobored.banktivitysync.service.scrapers.pages.ocbc.OCBCLoginPage;
import org.lolobored.banktivitysync.utils.AccountUtils;
import org.lolobored.banktivitysync.utils.FileUtility;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class OCBCServiceImpl implements OCBCService {

  private final Logger logger = LoggerFactory.getLogger(OCBCServiceImpl.class);

  private static final String CURRENCY = "SGD";

  @Autowired private InvestmentService ocbcInvestmentService;
  @Autowired private OCBCCSVConversionService ocbccsvConversionService;
  @Autowired private OCBCCreditCSVConversionService ocbcCreditCSVConversionService;

  @Override
  public List<Statement> downloadStatements(WebDriver webDriver, Site site, String downloadDir)
      throws Exception {
    List<Statement> statements = new ArrayList<>();
    WebDriverWait wait = new WebDriverWait(webDriver, Duration.ofSeconds(site.getWaitTime()));
    File downloads = new File(downloadDir);

    OCBCLoginPage loginPage = new OCBCLoginPage(webDriver, wait);
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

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

    for (Account account : site.getAccounts()) {
      // without a Banktivity account there is nothing to import
      if (Account.INVESTMENT.equals(account.getType()) && account.importsTransactions()) {
        try {
          statements.add(
              InvestmentPlanner.toStatement(
                  account.getId(),
                  CURRENCY,
                  ocbcInvestmentService.download(webDriver, wait, account)));
        } catch (Exception e) {
          // the accounts above are complete: they don't have to wait for this one
          logger.error(
              "Investment account [{}] could not be read, nothing is imported for it",
              account.getId(),
              e);
        }
      }
    }

    return statements;
  }
}
