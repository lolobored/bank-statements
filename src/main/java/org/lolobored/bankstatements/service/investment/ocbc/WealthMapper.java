package org.lolobored.bankstatements.service.investment.ocbc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.lolobored.bankstatements.service.investment.FundSymbols;
import org.lolobored.bankstatements.service.investment.InvestmentEntry;

/**
 * Turns OCBC's Wealth Portfolio rows into what Banktivity should get. A row that isn't understood
 * completely is reported and never guessed.
 */
public final class WealthMapper {

  static final String LOAN_INTEREST_CATEGORY = "Investment loan interest";
  static final String FEES_CATEGORY = "Fees";
  static final String INTEREST_CATEGORY = "Interest Paid";

  private static final String DIVIDENDS = "dividends";
  private static final String SELL = "sell";
  private static final String SALE_CASH = "securities sale";
  private static final String TRANSFER = "transfer";
  private static final String DRAWDOWN = "loan drawdown";
  private static final String REPAYMENT = "loan principal repayment";

  /** What the loan itself did, shown beside the row of the cash with the opposite amount. */
  private static final Map<String, String> CASH_TYPE_OF_LOAN_ROW =
      Map.of("- loan drawdown", DRAWDOWN, "- reimbursement of capital", REPAYMENT);

  private static final String LOAN_INTEREST = "int-pmt on loan";
  private static final String REDEMPTION_FEE = "redemption fee";
  private static final String INTEREST = "interest paid or received";

  /** A row left out, and why. */
  public record Skipped(WealthRow row, String reason) {}

  /**
   * @param renewals the drawdowns and repayments that cancel out, which aren't created
   * @param toReport the rows to look at by hand, which aren't created either
   */
  public record Result(
      List<InvestmentEntry> entries, List<WealthRow> renewals, List<Skipped> toReport) {}

  private final Map<String, String> funds;
  private final String loanAccount;
  private final LocalDate importFrom;

  private final List<InvestmentEntry> entries = new ArrayList<>();
  private final List<WealthRow> renewals = new ArrayList<>();
  private final List<Skipped> toReport = new ArrayList<>();

  private WealthMapper(Map<String, String> funds, String loanAccount, LocalDate importFrom) {
    this.funds = funds;
    this.loanAccount = loanAccount;
    this.importFrom = importFrom;
  }

  /**
   * @param funds Banktivity's symbol by OCBC's fund name
   * @param loanAccount the loan's account in Banktivity
   * @param importFrom rows before this date are left out
   */
  public static Result map(
      List<WealthRow> rows, Map<String, String> funds, String loanAccount, LocalDate importFrom) {
    WealthMapper mapper = new WealthMapper(funds, loanAccount, importFrom);
    mapper.mapAll(rows);
    return new Result(
        List.copyOf(mapper.entries), List.copyOf(mapper.renewals), List.copyOf(mapper.toReport));
  }

  private void mapAll(List<WealthRow> all) {
    List<WealthRow> rows = new ArrayList<>();
    for (WealthRow row : all) {
      if (row.date() == null) report(row, "no date");
      else if (!row.date().isBefore(importFrom)) rows.add(row);
    }
    dropLoanRows(rows);
    takeRenewals(rows);

    Map<String, List<WealthRow>> sales = new LinkedHashMap<>();
    for (WealthRow row : rows) {
      String type = normalize(row.type());
      if (type.equals(SELL) || type.equals(SALE_CASH)) {
        sales.computeIfAbsent(row.reference(), r -> new ArrayList<>()).add(row);
      } else {
        mapCash(type, row);
      }
    }
    sales.values().forEach(this::mapSale);
  }

  /** The transfer made from the cash's row has both sides. Without that row, it is reported. */
  private static void dropLoanRows(List<WealthRow> rows) {
    List<WealthRow> cashRows = new ArrayList<>(rows);
    for (WealthRow loan : List.copyOf(rows)) {
      String cashType = CASH_TYPE_OF_LOAN_ROW.get(normalize(loan.type()));
      if (cashType == null || loan.amount() == null) continue;
      for (WealthRow cash : cashRows) {
        if (normalize(cash.type()).equals(cashType)
            && cash.date().equals(loan.date())
            && Objects.equals(cash.reference(), loan.reference())
            && cash.amount() != null
            && cash.amount().negate().compareTo(loan.amount()) == 0) {
          removeSame(cashRows, cash);
          removeSame(rows, loan);
          break;
        }
      }
    }
  }

  /** A loan that is renewed is repaid and drawn again on the same day: no cash moves. */
  private void takeRenewals(List<WealthRow> rows) {
    for (WealthRow drawn : List.copyOf(rows)) {
      if (!normalize(drawn.type()).equals(DRAWDOWN) || drawn.amount() == null) continue;
      for (int i = 0; i < rows.size(); i++) {
        WealthRow repaid = rows.get(i);
        if (normalize(repaid.type()).equals(REPAYMENT)
            && repaid.amount() != null
            && repaid.date().equals(drawn.date())
            && repaid.amount().signum() != 0
            && repaid.amount().negate().compareTo(drawn.amount()) == 0) {
          rows.remove(i);
          removeSame(rows, drawn);
          renewals.add(drawn);
          renewals.add(repaid);
          break;
        }
      }
    }
  }

  /** By identity: two rows can be equal. */
  private static void removeSame(List<WealthRow> rows, WealthRow row) {
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i) == row) {
        rows.remove(i);
        return;
      }
    }
  }

  private void mapCash(String type, WealthRow row) {
    if (row.amount() == null || row.amount().signum() == 0) {
      report(row, "no amount");
      return;
    }
    int sign = row.amount().signum();
    switch (type) {
      case DIVIDENDS -> {
        String symbol = symbol(row);
        if (symbol == null) report(row, "fund not in the config: " + row.fund());
        else if (sign < 0) report(row, "negative dividend");
        else
          entries.add(
              new InvestmentEntry.Dividend(row.reference(), row.date(), row.amount(), symbol));
      }
      case TRANSFER -> transfer(row, null);
      case DRAWDOWN -> {
        if (sign < 0) report(row, "a drawdown that takes cash out");
        else transfer(row, loanAccount);
      }
      case REPAYMENT -> {
        if (sign > 0) report(row, "a repayment that brings cash in");
        else transfer(row, loanAccount);
      }
      case LOAN_INTEREST -> categorise(row, LOAN_INTEREST_CATEGORY);
      case REDEMPTION_FEE -> categorise(row, FEES_CATEGORY);
      case INTEREST -> categorise(row, INTEREST_CATEGORY);
      default -> report(row, "unknown type: " + row.type());
    }
  }

  private void transfer(WealthRow row, String otherAccount) {
    entries.add(
        new InvestmentEntry.Transfer(
            row.reference(), typeOf(row), row.date(), row.amount(), otherAccount));
  }

  private void categorise(WealthRow row, String category) {
    entries.add(
        new InvestmentEntry.Categorised(
            row.reference(), typeOf(row), row.date(), row.amount(), category));
  }

  /** One row has the units and their price, the other the cash, which is lower by the fee. */
  private void mapSale(List<WealthRow> rows) {
    List<WealthRow> sells = rows.stream().filter(r -> normalize(r.type()).equals(SELL)).toList();
    List<WealthRow> cash = rows.stream().filter(r -> !sells.contains(r)).toList();
    String problem = saleProblem(sells, cash);
    if (problem != null) {
      rows.forEach(r -> report(r, problem));
      return;
    }
    WealthRow sell = sells.get(0);
    BigDecimal units = sell.units().abs();
    BigDecimal received = cash.get(0).amount();
    BigDecimal fee =
        units.multiply(sell.price()).subtract(received).setScale(2, RoundingMode.HALF_UP);
    if (fee.signum() < 0) {
      if (fee.negate().compareTo(priceRounding(units)) > 0) {
        rows.forEach(r -> report(r, "more cash than units x price"));
        return;
      }
      fee = BigDecimal.ZERO;
    }
    entries.add(
        new InvestmentEntry.Sell(
            sell.reference(), sell.date(), received, symbol(sell), units, sell.price(), fee));
  }

  private String saleProblem(List<WealthRow> sells, List<WealthRow> cash) {
    if (sells.size() != 1 || cash.size() != 1) {
      return "a sale needs one SELL and one Securities Sale with the same reference";
    }
    WealthRow sell = sells.get(0);
    WealthRow received = cash.get(0);
    if (sell.reference() == null || sell.reference().isBlank()) return "a sale with no reference";
    if (!sell.date().equals(received.date())) return "the two rows of the sale differ in date";
    if (symbol(sell) == null) return "fund not in the config: " + sell.fund();
    if (sell.units() == null || sell.units().signum() == 0) return "a sale with no units";
    if (sell.price() == null || sell.price().signum() <= 0) return "a sale with no price";
    if (received.amount() == null || received.amount().signum() <= 0) return "a sale with no cash";
    if (sell.amount() != null && sell.amount().abs().compareTo(received.amount()) != 0) {
      return "the two rows of the sale differ in amount";
    }
    return null;
  }

  /** As banktivity-cli accepts it: prices have 4 decimals, so units x price can be this far off. */
  private static BigDecimal priceRounding(BigDecimal units) {
    return units.multiply(new BigDecimal("0.00005")).add(new BigDecimal("0.01"));
  }

  private String symbol(WealthRow row) {
    return FundSymbols.find(funds, row.fund());
  }

  private static String typeOf(WealthRow row) {
    return row.type().replaceAll("\\s+", " ").trim();
  }

  private void report(WealthRow row, String reason) {
    toReport.add(new Skipped(row, reason));
  }

  private static String normalize(String text) {
    return FundSymbols.normalize(text);
  }
}
