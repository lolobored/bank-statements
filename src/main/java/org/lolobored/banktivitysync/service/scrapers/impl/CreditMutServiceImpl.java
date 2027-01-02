package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.apache.commons.io.FileUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.conversion.CreditMutCSVConversionService;
import org.lolobored.banktivitysync.service.scrapers.CreditMutService;
import org.lolobored.banktivitysync.service.scrapers.pages.creditmut.CreditMutDownloadPage;
import org.lolobored.banktivitysync.service.scrapers.pages.creditmut.CreditMutLoginPage;
import org.lolobored.banktivitysync.utils.FileUtility;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class CreditMutServiceImpl implements CreditMutService {

  @Autowired private CreditMutCSVConversionService creditMutCSVConversionService;

  @Override
  public List<Statement> downloadStatements(WebDriver webDriver, Site site, String downloadDir)
      throws IOException, InterruptedException, ParseException {
    List<Statement> statements = new ArrayList<>();
    WebDriverWait wait = new WebDriverWait(webDriver, Duration.ofSeconds(site.getWaitTime()));

    File downloads = new File(downloadDir);
    FileUtils.deleteDirectory(downloads);
    downloads.mkdirs();

    CreditMutLoginPage loginPage = new CreditMutLoginPage(webDriver, wait);
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    CreditMutDownloadPage downloadPage = new CreditMutDownloadPage(webDriver, wait);
    downloadPage.navigateToDownload();
    downloadPage.selectCsvFormat();

    int i = 0;
    WebElement previousCheckbox = null;
    while (true) {
      WebElement checkbox = downloadPage.findAccountCheckbox(i);
      if (checkbox == null) break;

      if (previousCheckbox != null) previousCheckbox.click();
      checkbox.click();
      downloadPage.clickDownload();

      String filename = FileUtility.getDownloadedFilename(downloads, site.getWaitTime());
      String accountNumber = filename.replace(".csv", "");
      String csv =
          FileUtility.readDownloadedFile(
              downloads, site.getWaitTime(), StandardCharsets.ISO_8859_1);
      statements.add(
          creditMutCSVConversionService.convertTableToTransactions(
              accountNumber, Statement.DEBIT_ACCOUNT, csv));

      previousCheckbox = checkbox;
      i++;
    }

    if (statements.isEmpty()) {
      throw new IOException("Credit Mutuel's download page doesn't list any account");
    }
    return statements;
  }
}
