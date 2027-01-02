package org.lolobored.banktivitysync.service.scrapers;

import java.io.IOException;
import java.text.ParseException;
import java.util.List;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.config.Site;
import org.openqa.selenium.WebDriver;

public interface BankGenericService {

  List<Statement> downloadStatements(WebDriver webDriver, Site site, String downloadDir)
      throws InterruptedException, IOException, ParseException, Exception;
}
