package org.lolobored.banktivitysync.utils;

import java.util.Collection;
import java.util.regex.Pattern;

/** What may be logged of a failure: nothing that could be an account's id or number. */
public final class Failures {

  /** Six digits or more, however they are grouped. */
  private static final Pattern NUMBER = Pattern.compile("\\d(?:[ -]?\\d){5,}");

  private static final String HIDDEN = "***";

  private Failures() {}

  /** The failure's text, or its kind when it has none. */
  public static String text(Exception e, Collection<String> ids) {
    return text(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName(), ids);
  }

  /** A text that isn't ours, without these ids or any number that could be one. */
  public static String text(String text, Collection<String> ids) {
    for (String id : ids) {
      // the pages compare ids without spaces and hyphens, and say them that way
      for (String form : new String[] {id, AccountUtils.getCleanedAccount(id)}) {
        text =
            Pattern.compile(Pattern.quote(form), Pattern.CASE_INSENSITIVE)
                .matcher(text)
                .replaceAll(HIDDEN);
      }
    }
    return NUMBER.matcher(text).replaceAll(HIDDEN);
  }

  /** A copy to log: the same stack trace, without the causes and with the text above. */
  public static Exception copy(Exception e, Collection<String> ids) {
    Exception copy = new Exception(e.getClass().getSimpleName() + ": " + text(e, ids));
    copy.setStackTrace(e.getStackTrace());
    return copy;
  }
}
