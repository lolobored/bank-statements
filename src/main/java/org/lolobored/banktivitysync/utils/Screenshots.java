package org.lolobored.banktivitysync.utils;

import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import org.apache.commons.io.FileUtils;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;

/** Keeps a picture of the page a site failed on. */
public final class Screenshots {

  private static final Logger logger = LoggerFactory.getLogger(Screenshots.class);

  private Screenshots() {}

  /** The folder of the --screenshots option, by default the Downloads folder. */
  public static File directory(ApplicationArguments args) {
    return args.containsOption("screenshots")
        ? new File(args.getOptionValues("screenshots").get(0))
        : new File(System.getProperty("user.home"), "Downloads");
  }

  /** Only logs when no picture can be taken: the failure it is for matters more. */
  public static void save(WebDriver driver, String site, File directory) {
    try {
      File screenshot = ((TakesScreenshot) driver).getScreenshotAs(OutputType.FILE);
      String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
      File dest = new File(directory, "error-" + site + "-" + timestamp + ".png");
      FileUtils.copyFile(screenshot, dest);
      logger.error("Screenshot for [{}] saved to: {}", site, dest.getAbsolutePath());
    } catch (Exception e) {
      logger.warn("Could not take error screenshot for [{}]: {}", site, e.getMessage());
    }
  }
}
