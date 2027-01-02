package org.lolobored.bankstatements.service.investment.ocbc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Understands the texts of OCBC's Wealth Portfolio tables. */
public final class WealthRowParser {

  private static final Pattern DATE = Pattern.compile("(\\d{1,2})-([A-Za-z]{3})[a-z]*-(\\d{2})");
  private static final List<String> MONTHS =
      List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

  /** "SELL - Some Fund"; the loan's own rows start with the dash instead. */
  private static final Pattern TYPE_AND_FUND = Pattern.compile("(\\w[^-]*?) - (.+)");

  /** "12.34-Some Fund", with the amount or the units first. */
  private static final Pattern NUMBER_AND_FUND = Pattern.compile("-?[\\d.,]+-(.+)");

  private static final String REFERENCE = "Ref No ";

  private WealthRowParser() {}

  /**
   * @param tradeDate the first of the row's two dates, when the operation was made
   * @param title the first line of the description
   * @param detail its second line
   */
  public static WealthRow parse(
      String tradeDate,
      String title,
      String detail,
      String reference,
      String units,
      String price,
      String amount) {
    String type = clean(title);
    String fund = null;
    Matcher inTitle = TYPE_AND_FUND.matcher(type);
    Matcher inDetail = NUMBER_AND_FUND.matcher(clean(detail));
    if (inTitle.matches()) {
      type = inTitle.group(1);
      fund = inTitle.group(2);
    } else if (inDetail.matches()) {
      fund = inDetail.group(1);
    }
    String ref = clean(reference);
    if (ref.startsWith(REFERENCE)) ref = ref.substring(REFERENCE.length());
    return new WealthRow(
        ref, date(tradeDate), type, fund, number(units), number(price), number(amount));
  }

  /** "30-Sept-26": OCBC writes September with four letters. */
  static LocalDate date(String text) {
    Matcher m = DATE.matcher(clean(text));
    int month = m.matches() ? MONTHS.indexOf(m.group(2).toLowerCase(Locale.ROOT)) + 1 : 0;
    if (month == 0) throw new IllegalArgumentException("Not a date: " + text);
    return LocalDate.of(2000 + Integer.parseInt(m.group(3)), month, Integer.parseInt(m.group(1)));
  }

  /** "-1,234.50 SGD"; null when empty. */
  public static BigDecimal number(String text) {
    String digits = clean(text).replaceAll("[A-Z]{3}$", "").replace(",", "").trim();
    return digits.isEmpty() ? null : new BigDecimal(digits);
  }

  private static String clean(String text) {
    return text == null ? "" : text.replaceAll("[\\s\\u00a0]+", " ").trim();
  }
}
