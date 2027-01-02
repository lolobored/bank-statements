package org.lolobored.banktivitysync.service.sites;

import java.nio.file.Path;
import org.lolobored.banktivitysync.model.config.Site;
import org.openqa.selenium.WebDriver;

/** Reads one site, in a browser that is opened and closed for it. */
public interface SiteService {

  /**
   * @param downloads a folder that only this site downloads to
   */
  SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted) throws Exception;
}
