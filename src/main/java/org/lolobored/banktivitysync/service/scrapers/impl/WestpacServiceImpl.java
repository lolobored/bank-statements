package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.io.IOException;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.io.FileUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.conversion.WestpacCSVConversionService;
import org.lolobored.banktivitysync.service.scrapers.WestpacService;
import org.lolobored.banktivitysync.service.scrapers.pages.westpac.WestpacExportPage;
import org.lolobored.banktivitysync.service.scrapers.pages.westpac.WestpacLoginPage;
import org.lolobored.banktivitysync.utils.FileUtility;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class WestpacServiceImpl implements WestpacService {

  @Autowired private WestpacCSVConversionService westpacCSVConversionService;

  @Override
  public List<Statement> downloadStatements(WebDriver webDriver, Site site, String downloadDir)
      throws InterruptedException, IOException, ParseException {
    List<Statement> statements = new ArrayList<>();
    WebDriverWait wait = new WebDriverWait(webDriver, Duration.ofSeconds(site.getWaitTime()));

    File downloads = new File(downloadDir);
    FileUtils.deleteDirectory(downloads);
    downloads.mkdirs();

    WestpacLoginPage loginPage = new WestpacLoginPage(webDriver, wait);
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    WestpacExportPage exportPage = new WestpacExportPage(webDriver, wait);
    exportPage.navigateToExport();
    exportPage.downloadCsv();

    String csv = FileUtility.readDownloadedFile(downloads, site.getWaitTime());
    statements.add(
        westpacCSVConversionService.convertTableToTransactions(
            site.getAccounts().get(0).getId(), Statement.CREDIT_CARD, csv));

    return statements;
  }
}
