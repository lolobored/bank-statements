package org.lolobored.banktivitysync.service.scrapers.impl;

import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.model.Transaction;
import org.lolobored.banktivitysync.model.config.Site;
import org.lolobored.banktivitysync.service.conversion.RevolutCSVConversionService;
import org.lolobored.banktivitysync.service.scrapers.RevolutService;
import org.lolobored.banktivitysync.service.sites.SiteResult;
import org.lolobored.banktivitysync.service.sites.Wanted;
import org.openqa.selenium.WebDriver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Reads the statements downloaded by hand. The files are only read: each statement says which one
 * it comes from, for the run to delete it once it is imported.
 */
@Service
public class RevolutServiceImpl implements RevolutService {

  @Autowired private RevolutCSVConversionService revolutCSVConversionService;

  @Override
  public SiteResult download(WebDriver driver, Site site, Path downloads, Wanted wanted)
      throws IOException {
    List<Statement> statements = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    File directory = new File(site.getStatementsDirectory());
    if (!directory.exists()) return new SiteResult(statements, List.of(), problems);

    // by account, how many times each transaction is in one of the files read so far
    Map<String, Map<Transaction, Integer>> known = new HashMap<>();
    List<File> files =
        FileUtils.listFiles(directory, new String[] {"csv"}, false).stream()
            .filter(file -> file.getName().startsWith("Revolut-"))
            .sorted()
            .toList();
    for (File file : files) {
      try {
        Statement statement = read(file);
        dropShared(
            statement, known.computeIfAbsent(statement.getAccountNumber(), a -> new HashMap<>()));
        statements.add(statement);
      } catch (IOException | RuntimeException e) {
        // the message may quote the file
        problems.add(
            "["
                + file.getName()
                + "] could not be read as a Revolut statement ("
                + e.getClass().getSimpleName()
                + "): the file is left where it is");
      }
    }
    if (statements.isEmpty() && !problems.isEmpty()) {
      throw new IOException(String.join("; ", problems));
    }
    return new SiteResult(statements, List.of(), problems);
  }

  private Statement read(File file) throws IOException {
    String csv = FileUtils.readFileToString(file, Charset.defaultCharset());
    String accountName = StringUtils.substringBefore(file.getName(), "-Statement").toLowerCase();
    Statement statement =
        revolutCSVConversionService.convertTableToTransactions(
            accountName, Statement.DEBIT_ACCOUNT, csv);
    // without its header either, it isn't a statement with nothing in it
    if (statement.getTransactions().isEmpty() && statement.getCurrency() == null) {
      throw new IllegalArgumentException("no Revolut header");
    }
    statement.setSource(file.toPath());
    return statement;
  }

  /**
   * Files stay until they are imported, so the same days may have been downloaded twice. What an
   * earlier file of the account has too is dropped, as often as it is there: a transaction that one
   * file repeats is a real one.
   */
  private static void dropShared(Statement statement, Map<Transaction, Integer> known) {
    Map<Transaction, Integer> shared = new HashMap<>(known);
    List<Transaction> kept = new ArrayList<>();
    for (Transaction tx : statement.getTransactions()) {
      if (shared.getOrDefault(tx, 0) > 0) {
        shared.merge(tx, -1, Integer::sum);
      } else {
        kept.add(tx);
        known.merge(tx, 1, Integer::sum);
      }
    }
    statement.setTransactions(kept);
  }
}
