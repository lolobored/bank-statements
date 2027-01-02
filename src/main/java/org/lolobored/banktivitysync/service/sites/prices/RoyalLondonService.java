package org.lolobored.banktivitysync.service.sites.prices;

import java.nio.file.Path;
import java.time.LocalDate;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.browser.OpenBrowsers;
import org.lolobored.banktivitysync.service.investment.policy.FundTransactionTable;
import org.lolobored.banktivitysync.service.investment.policy.RoyalLondonTransactionTable;
import org.lolobored.banktivitysync.service.otp.OtpGate;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.SiteService;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.lolobored.banktivitysync.service.sites.prices.pages.RoyalLondonFundPage;
import org.lolobored.banktivitysync.service.sites.prices.pages.RoyalLondonLoginPage;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.stereotype.Service;

/** The fund prices and reinvested dividends of Royal London policies. */
@Service
public class RoyalLondonService implements SiteService {

  private static final Logger logger = LoggerFactory.getLogger(RoyalLondonService.class);

  private final OtpGate otpGate;
  private final OpenBrowsers openBrowsers;
  private final ApplicationArguments arguments;

  public RoyalLondonService(
      OtpGate otpGate, OpenBrowsers openBrowsers, ApplicationArguments arguments) {
    this.otpGate = otpGate;
    this.openBrowsers = openBrowsers;
    this.arguments = arguments;
  }

  @Override
  public SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted)
      throws Exception {
    logger.info("Logging in to Royal London...");
    Site.Otp otp = site.getOtp() == null ? new Site.Otp(null, null) : site.getOtp();
    RoyalLondonLoginPage loginPage =
        new RoyalLondonLoginPage(driver, site.getWaitTime(), otpGate, otp.sender(), otp.keyword());
    loginPage.login(site.getUrl(), site.getUsername(), site.getPassword());

    RoyalLondonFundPage fundPage =
        new RoyalLondonFundPage(driver, site.getWaitTime(), driver.getCurrentUrl());
    return PolicyPrices.read(
        site,
        wanted,
        fundPage::readFunds,
        null,
        policy -> {
          LocalDate today = LocalDate.now();
          LocalDate from = today.minusDays(FundTransactionTable.MAX_AGE_DAYS);
          return RoyalLondonTransactionTable.read(policy, fundPage.readTransactions(from), today);
        },
        driver,
        openBrowsers,
        arguments);
  }
}
