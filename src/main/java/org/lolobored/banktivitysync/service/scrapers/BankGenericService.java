package org.lolobored.banktivitysync.service.scrapers;

import java.io.IOException;
import java.nio.file.Path;
import java.text.ParseException;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.WebDriver;

public interface BankGenericService extends SiteService {

  List<Statement> downloadStatements(WebDriver webDriver, Site site, String downloadDir)
      throws InterruptedException, IOException, ParseException, Exception;

  @Override
  default SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted)
      throws Exception {
    return new SiteResult(
        downloadStatements(driver, site, downloads.toString()), List.of(), List.of());
  }
}
