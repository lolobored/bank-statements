package org.lolobored.banktivitysync;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.lolobored.banktivitysync.model.banktivity.SyncSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The part of a run that writes, once the sites were read, and what the user is told of it. */
final class SyncRun {

  private static final Logger logger = LoggerFactory.getLogger(SyncRun.class);

  @FunctionalInterface
  interface Step {
    /** Whether all went well. */
    boolean run() throws Exception;
  }

  private SyncRun() {}

  /**
   * Transactions, then prices, whatever happened to the transactions: creating a trade may write
   * its own price for that day. No step starts once the run is interrupted.
   *
   * @return true when both went well, and the run wasn't interrupted
   */
  static boolean write(BooleanSupplier interrupted, Step transactions, Step prices) {
    boolean transactionsDone = run("transactions", interrupted, transactions);
    boolean pricesDone = run("prices", interrupted, prices);
    return transactionsDone && pricesDone && !interrupted.getAsBoolean();
  }

  private static boolean run(String what, BooleanSupplier interrupted, Step step) {
    if (interrupted.getAsBoolean()) return false;
    try {
      return step.run();
    } catch (Exception e) {
      logger.error("The {} failed", what, e);
      return false;
    }
  }

  /** What is shown at the end of a run. */
  static final class Summary {
    private final List<String> results = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();

    void transactions(int created, int matched, int failed) {
      results.add(
          "Transactions: "
              + created
              + " created, "
              + (matched > 0 ? matched + " matched, " : "")
              + failed
              + " failed");
    }

    /** Says nothing when every credit of a policy was created, or is in Banktivity. */
    void dividends(int notCreated) {
      if (notCreated == 0) return;
      results.add(
          "Dividends: "
              + notCreated
              + (notCreated == 1 ? " credit" : " credits")
              + " not created, to check by hand");
    }

    /** Says nothing when every purchase and fee of a policy was created, or is in Banktivity. */
    void policyTrades(int notCreated) {
      if (notCreated == 0) return;
      results.add("Policy transactions: " + notCreated + " not created, to check by hand");
    }

    void prices(SyncSummary prices) {
      results.add(
          "Prices: "
              + prices.imported()
              + " imported, "
              + prices.updated()
              + " updated, "
              + prices.unchanged()
              + " unchanged, "
              + prices.pending()
              + " pending");
      problems.addAll(prices.problems());
    }

    void problem(String problem) {
      problems.add(problem);
    }

    /** The step, whose exception becomes a problem too. */
    Step recording(String what, Step step) {
      return () -> {
        try {
          return step.run();
        } catch (Exception e) {
          problem(what + ": " + (e.getMessage() != null ? e.getMessage() : e.toString()));
          throw e;
        }
      };
    }

    List<String> results() {
      return results;
    }

    List<String> problems() {
      return problems;
    }
  }
}
