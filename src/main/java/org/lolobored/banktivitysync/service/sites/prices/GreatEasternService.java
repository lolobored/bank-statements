package org.lolobored.banktivitysync.service.sites.prices;

import java.nio.file.Path;
import java.time.LocalDate;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionTable;
import org.lolobored.banktivitysync.service.otp.OtpGate;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.service.sites.prices.pages.GreatEasternFundPage;
import org.lolobored.banktivitysync.service.sites.prices.pages.GreatEasternLoginPage;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Service;

/** The fund prices and dividends of Great Eastern policies. */
@Service
public class GreatEasternService implements SiteService {

  private static final Logger logger = LoggerFactory.getLogger(GreatEasternService.class);

  private final OtpGate otpGate;
  private final OpenBrowsers openBrowsers;
  private final ApplicationArguments arguments;

  public GreatEasternService(
      OtpGate otpGate, OpenBrowsers openBrowsers, ApplicationArguments arguments) {
    this.otpGate = otpGate;
    this.openBrowsers = openBrowsers;
    this.arguments = arguments;
  }

  @Override
  public SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted)
      throws Exception {
    logger.info("Logging in to Great Eastern...");
    Site.Otp otp = site.getOtp() == null ? new Site.Otp(null, null) : site.getOtp();
    GreatEasternLoginPage loginPage =
        new GreatEasternLoginPage(driver, site.getWaitTime(), otpGate, otp.sender(), otp.keyword());
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    String dashboardUrl = driver.getCurrentUrl();
    GreatEasternFundPage fundPage =
        new GreatEasternFundPage(driver, site.getWaitTime(), dashboardUrl);
    return PolicyPrices.read(
        site,
        wanted,
        fundPage::readFunds,
        fundPage::readDividends,
        policy -> {
          LocalDate today = LocalDate.now();
          LocalDate from = today.minusDays(FundTransactionTable.MAX_AGE_DAYS);
          return FundTransactionTable.read(policy, fundPage.readFundTransactions(from), today);
        },
        driver,
        openBrowsers,
        arguments);
  }
}
