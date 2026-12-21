package id.modefashion.printer.document;

import java.util.Locale;

/** Protocol v1 document kinds supported by the monitor's controlled reprint feature. */
public enum DocumentKind {
  RECEIPT("receipt"),
  BILL("bill"),
  TICKET("ticket");

  private final String wireName;

  DocumentKind(String wireName) {
    this.wireName = wireName;
  }

  public String wireName() {
    return wireName;
  }

  /** Returns the kind for a protocol wire value, or {@code null} if it is not supported. */
  public static DocumentKind fromWireName(String value) {
    if (value == null) {
      return null;
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    for (DocumentKind kind : values()) {
      if (kind.wireName.equals(normalized)) {
        return kind;
      }
    }
    return null;
  }
}
