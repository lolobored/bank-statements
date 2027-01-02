package org.lolobored.banktivitysync.service.investment;

import java.math.BigDecimal;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import org.lolobored.banktivitysync.model.banktivity.BanktivityTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade;
import org.lolobored.banktivitysync.service.investment.policy.PolicyTrade.Kind;

/**
 * What Banktivity has of the trades of policies. Each of its entries settles one trade at most.
 *
 * @param missing those it doesn't have, oldest first
 * @param unclear those with an entry of which only the units or only the amount agree: one of its
 *     figures may have been typed wrong
 */
record TradeComparison(List<PolicyTrade> missing, List<Doubt> unclear) {

  record Doubt(PolicyTrade trade, BanktivityTrade entry) {}

  /** Units have 2 decimals, and Banktivity stores them as binary floats. */
  private static final BigDecimal SAME_UNITS = new BigDecimal("0.005");

  private record Pair(int trade, BanktivityTrade entry, long days) {}

  static TradeComparison of(List<PolicyTrade> trades, Map<String, List<BanktivityTrade>> existing) {
    // by position, as two policies can have equal trades
    Map<Integer, BanktivityTrade> settled = new LinkedHashMap<>();
    Map<Integer, BanktivityTrade> unclear = new LinkedHashMap<>();
    Map<BanktivityTrade, Boolean> taken = new IdentityHashMap<>();
    // every exact one first, so that no doubt takes the entry of another trade
    pair(trades, existing, taken, settled, settled, (t, e) -> sameUnits(t, e) && sameAmount(t, e));
    pair(trades, existing, taken, settled, unclear, (t, e) -> sameUnits(t, e) || sameAmount(t, e));

    List<PolicyTrade> missing = new ArrayList<>();
    List<Doubt> doubts = new ArrayList<>();
    for (int i = 0; i < trades.size(); i++) {
      if (unclear.containsKey(i)) doubts.add(new Doubt(trades.get(i), unclear.get(i)));
      else if (!settled.containsKey(i)) missing.add(trades.get(i));
    }
    missing.sort(Comparator.comparing(PolicyTrade::date));
    return new TradeComparison(missing, doubts);
  }

  /** Pairs what is left, the nearest dates first. */
  private static void pair(
      List<PolicyTrade> trades,
      Map<String, List<BanktivityTrade>> existing,
      Map<BanktivityTrade, Boolean> taken,
      Map<Integer, BanktivityTrade> settled,
      Map<Integer, BanktivityTrade> result,
      BiPredicate<PolicyTrade, BanktivityTrade> agree) {
    List<Pair> pairs = new ArrayList<>();
    for (int i = 0; i < trades.size(); i++) {
      PolicyTrade trade = trades.get(i);
      if (settled.containsKey(i)) continue;
      for (BanktivityTrade entry : existing.get(trade.banktivityAccount())) {
        long days = Math.abs(ChronoUnit.DAYS.between(trade.date(), entry.date()));
        if (days <= trade.dateTolerance()
            && trade.symbol().equalsIgnoreCase(entry.symbol())
            && entry.units().signum() == (trade.kind() == Kind.PURCHASE ? 1 : -1)
            && agree.test(trade, entry)) {
          pairs.add(new Pair(i, entry, days));
        }
      }
    }
    pairs.sort(Comparator.comparingLong(Pair::days));
    for (Pair pair : pairs) {
      if (result.containsKey(pair.trade()) || taken.containsKey(pair.entry())) continue;
      result.put(pair.trade(), pair.entry());
      taken.put(pair.entry(), true);
    }
  }

  private static boolean sameUnits(PolicyTrade trade, BanktivityTrade entry) {
    return trade.units().subtract(entry.units().abs()).abs().compareTo(SAME_UNITS) < 0;
  }

  private static boolean sameAmount(PolicyTrade trade, BanktivityTrade entry) {
    return trade.amount().compareTo(entry.amount().abs()) == 0;
  }
}
