package org.lolobored.banktivitysync.service.sites;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.lolobored.banktivitysync.model.Statement;
import org.lolobored.banktivitysync.service.dividends.PolicyDividend;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.prices.FundPrice;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads the sites, all at the same time or one after the other. */
public final class SiteRunner {

  private static final Logger logger = LoggerFactory.getLogger(SiteRunner.class);

  public record Task(String site, Callable<SiteResult> download) {}

  /**
   * Everything the sites returned, in the order of the tasks.
   *
   * @param toCheck what the user has to enter or check, by Banktivity account
   * @param problems each prefixed with "site: "
   * @param allFailed whether there were sites and none of them could be read
   */
  public record Outcome(
      List<Statement> statements,
      List<FundPrice> prices,
      List<String> problems,
      List<PolicyDividend> dividends,
      List<PolicyTrade> trades,
      Map<String, List<String>> toCheck,
      boolean allFailed) {}

  private SiteRunner() {}

  /** A failing site is reported in the outcome and doesn't stop the others. */
  public static Outcome run(List<Task> tasks, boolean sequential) throws InterruptedException {
    List<Statement> statements = new ArrayList<>();
    List<FundPrice> prices = new ArrayList<>();
    List<String> problems = new ArrayList<>();
    List<PolicyDividend> dividends = new ArrayList<>();
    List<PolicyTrade> trades = new ArrayList<>();
    Map<String, List<String>> toCheck = new LinkedHashMap<>();
    if (tasks.isEmpty()) {
      return new Outcome(statements, prices, problems, dividends, trades, toCheck, false);
    }
    int failed = 0;
    ExecutorService executor = Executors.newFixedThreadPool(sequential ? 1 : tasks.size());
    try {
      List<Future<SiteResult>> futures =
          executor.invokeAll(tasks.stream().map(SiteRunner::named).toList());
      for (int i = 0; i < tasks.size(); i++) {
        String site = tasks.get(i).site();
        try {
          SiteResult result = futures.get(i).get();
          statements.addAll(result.statements());
          prices.addAll(result.prices());
          dividends.addAll(result.dividends());
          trades.addAll(result.trades());
          result
              .toCheck()
              .forEach((account, texts) ->
                  toCheck.computeIfAbsent(account, a -> new ArrayList<>()).addAll(texts));
          result.problems().forEach(p -> problems.add(site + ": " + p));
        } catch (ExecutionException e) {
          Throwable cause = e.getCause();
          String message =
              cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
          problems.add(site + ": " + message);
          failed++;
        }
      }
    } finally {
      executor.shutdownNow();
    }
    return new Outcome(
        statements, prices, problems, dividends, trades, toCheck, failed == tasks.size());
  }

  /** Names the thread after the site: the log pattern prints it on every line. */
  private static Callable<SiteResult> named(Task task) {
    return () -> {
      Thread.currentThread().setName(task.site());
      try {
        return task.download().call();
      } catch (Throwable t) {
        logger.error("Site [{}] failed", task.site(), t);
        throw t;
      }
    };
  }
}
