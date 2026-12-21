package id.modefashion.printer.document;

import java.util.Objects;

/**
 * One already-laid-out line of a protocol v1 document.
 *
 * <p>Leading and trailing spaces are significant (the monitor centers and right-aligns text against
 * the 42-column 80 mm layout), so {@link #text()} is never trimmed.
 */
public final class DocumentLine {
  private final String text;
  private final DocumentLineStyle style;

  public DocumentLine(String text, DocumentLineStyle style) {
    if (text == null) {
      throw new IllegalArgumentException("text must not be null");
    }
    if (text.length() > DocumentData.MAX_LINE_TEXT_LENGTH) {
      throw new IllegalArgumentException(
          "line text exceeds maximum length " + DocumentData.MAX_LINE_TEXT_LENGTH);
    }
    for (int i = 0; i < text.length(); i++) {
      if (Character.isISOControl(text.charAt(i))) {
        throw new IllegalArgumentException("line text must not contain control characters");
      }
    }
    this.text = text;
    this.style = style == null ? DocumentLineStyle.NORMAL : style;
  }

  public String text() {
    return text;
  }

  public DocumentLineStyle style() {
    return style;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof DocumentLine)) {
      return false;
    }
    DocumentLine other = (DocumentLine) o;
    return text.equals(other.text) && style == other.style;
  }

  @Override
  public int hashCode() {
    return Objects.hash(text, style);
  }

  @Override
  public String toString() {
    // Never include receipt/customer text in toString/log output.
    return "DocumentLine{style=" + style + ", length=" + text.length() + '}';
  }
}
