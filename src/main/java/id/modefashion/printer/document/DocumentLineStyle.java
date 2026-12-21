package id.modefashion.printer.document;

import java.util.Locale;

/** Print emphasis styles carried on each protocol v1 document line. */
public enum DocumentLineStyle {
  NORMAL("normal"),
  BOLD("bold"),
  LARGE("large");

  private final String wireName;

  DocumentLineStyle(String wireName) {
    this.wireName = wireName;
  }

  public String wireName() {
    return wireName;
  }

  /** Returns the style for a protocol wire value, or {@code null} if it is not supported. */
  public static DocumentLineStyle fromWireName(String value) {
    if (value == null) {
      return null;
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    for (DocumentLineStyle style : values()) {
      if (style.wireName.equals(normalized)) {
        return style;
      }
    }
    return null;
  }
}
