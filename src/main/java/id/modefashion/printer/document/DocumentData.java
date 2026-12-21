package id.modefashion.printer.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Validated protocol v1 document payload: 80 mm receipt, table bill, or station ticket lines. */
public final class DocumentData {
  public static final int MIN_WIDTH = 20;
  public static final int MAX_WIDTH = 80;
  public static final int DEFAULT_COPIES = 1;
  public static final int MAX_COPIES = 5;
  public static final int MAX_LINE_TEXT_LENGTH = 500;

  private final DocumentKind kind;
  private final int width;
  private final List<DocumentLine> lines;
  private final int copies;

  public DocumentData(DocumentKind kind, int width, List<DocumentLine> lines, int copies) {
    if (kind == null) {
      throw new IllegalArgumentException("kind must not be null");
    }
    if (width < MIN_WIDTH || width > MAX_WIDTH) {
      throw new IllegalArgumentException(
          "width must be between " + MIN_WIDTH + " and " + MAX_WIDTH + ", got " + width);
    }
    if (lines == null || lines.isEmpty()) {
      throw new IllegalArgumentException("lines must contain at least one line");
    }
    if (copies < 1 || copies > MAX_COPIES) {
      throw new IllegalArgumentException(
          "copies must be between 1 and " + MAX_COPIES + ", got " + copies);
    }
    List<DocumentLine> copy = new ArrayList<DocumentLine>(lines.size());
    for (DocumentLine line : lines) {
      if (line == null) {
        throw new IllegalArgumentException("lines must not contain null");
      }
      copy.add(line);
    }
    this.kind = kind;
    this.width = width;
    this.lines = Collections.unmodifiableList(copy);
    this.copies = copies;
  }

  public DocumentKind kind() {
    return kind;
  }

  public int width() {
    return width;
  }

  public List<DocumentLine> lines() {
    return lines;
  }

  public int copies() {
    return copies;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof DocumentData)) {
      return false;
    }
    DocumentData other = (DocumentData) o;
    return kind == other.kind
        && width == other.width
        && copies == other.copies
        && lines.equals(other.lines);
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, width, lines, copies);
  }

  @Override
  public String toString() {
    // Omit line text so customer/receipt content never lands in logs.
    return "DocumentData{"
        + "kind=" + kind
        + ", width=" + width
        + ", lines=" + lines.size()
        + ", copies=" + copies
        + '}';
  }
}
