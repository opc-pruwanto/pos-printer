package id.modefashion.printer.label;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable value object describing 2-across (or N-across) roll-row sticker geometry in dots.
 */
public final class LabelGeometry {
  public static final int DEFAULT_ROW_WIDTH_DOTS = 688;
  public static final int DEFAULT_ROW_HEIGHT_DOTS = 240;
  public static final int DEFAULT_BOX_W_DOTS = 304;
  public static final int DEFAULT_BOX_H_DOTS = 240;
  public static final int DEFAULT_MARGIN_DOTS = 12;
  /** Upper safety cap on thermal-printer row and box dimensions to avoid OOM from config typos. */
  public static final int MAX_DIMENSION_DOTS = 4096;

  private static final LabelGeometry DEFAULTS =
      new LabelGeometry(
          DEFAULT_ROW_WIDTH_DOTS,
          DEFAULT_ROW_HEIGHT_DOTS,
          new int[] {16, 368},
          DEFAULT_BOX_W_DOTS,
          DEFAULT_BOX_H_DOTS,
          DEFAULT_MARGIN_DOTS);

  private final int rowWidthDots;
  private final int rowHeightDots;
  private final int[] colXDots;
  private final int boxWDots;
  private final int boxHDots;
  private final int marginDots;

  public LabelGeometry(
      int rowWidthDots,
      int rowHeightDots,
      int[] colXDots,
      int boxWDots,
      int boxHDots,
      int marginDots) {
    if (rowWidthDots <= 0 || rowWidthDots > MAX_DIMENSION_DOTS) {
      throw new IllegalArgumentException(
          "rowWidthDots must be in 1.." + MAX_DIMENSION_DOTS + ", got " + rowWidthDots);
    }
    if (rowHeightDots <= 0 || rowHeightDots > MAX_DIMENSION_DOTS) {
      throw new IllegalArgumentException(
          "rowHeightDots must be in 1.." + MAX_DIMENSION_DOTS + ", got " + rowHeightDots);
    }
    if (colXDots == null || colXDots.length == 0) {
      throw new IllegalArgumentException("colXDots must not be null or empty");
    }
    if (boxWDots <= 0 || boxWDots > MAX_DIMENSION_DOTS) {
      throw new IllegalArgumentException(
          "boxWDots must be in 1.." + MAX_DIMENSION_DOTS + ", got " + boxWDots);
    }
    if (boxHDots <= 0 || boxHDots > MAX_DIMENSION_DOTS) {
      throw new IllegalArgumentException(
          "boxHDots must be in 1.." + MAX_DIMENSION_DOTS + ", got " + boxHDots);
    }
    if (boxHDots > rowHeightDots) {
      throw new IllegalArgumentException(
          "boxHDots (" + boxHDots + ") exceeds rowHeightDots (" + rowHeightDots + ")");
    }
    if (marginDots < 0 || marginDots * 2 >= boxWDots || marginDots * 2 >= boxHDots) {
      throw new IllegalArgumentException(
          "marginDots (" + marginDots + ") must be >= 0 and fit within box "
              + boxWDots + "x" + boxHDots);
    }

    int[] copy = colXDots.clone();
    for (int i = 0; i < copy.length; i++) {
      int cx = copy[i];
      if (cx < 0 || cx + boxWDots > rowWidthDots) {
        throw new IllegalArgumentException(
            "Column " + i + " box [" + cx + ".." + (cx + boxWDots - 1)
                + "] exceeds rowWidthDots " + rowWidthDots);
      }
      if (i > 0 && copy[i - 1] + boxWDots > cx) {
        throw new IllegalArgumentException(
            "Sticker boxes overlap or are out of order between column " + (i - 1)
                + " (end " + (copy[i - 1] + boxWDots - 1) + ") and column " + i
                + " (start " + cx + ")");
      }
    }

    this.rowWidthDots = rowWidthDots;
    this.rowHeightDots = rowHeightDots;
    this.colXDots = copy;
    this.boxWDots = boxWDots;
    this.boxHDots = boxHDots;
    this.marginDots = marginDots;
  }

  /**
   * Returns the hardware-proven Argox OS-214NU 2-across defaults (688x240 row, boxes at x=16 and
   * x=368, each 304x240 with a 12-dot inner margin).
   */
  public static LabelGeometry defaults() {
    return DEFAULTS;
  }

  public int getRowWidthDots() {
    return rowWidthDots;
  }

  public int getRowHeightDots() {
    return rowHeightDots;
  }

  /** Returns a defensive copy of the column X offsets in dots. */
  public int[] getColXDots() {
    return colXDots.clone();
  }

  public int getColumnCount() {
    return colXDots.length;
  }

  public int getColX(int columnIndex) {
    return colXDots[columnIndex];
  }

  public int getBoxWDots() {
    return boxWDots;
  }

  public int getBoxHDots() {
    return boxHDots;
  }

  public int getMarginDots() {
    return marginDots;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof LabelGeometry)) {
      return false;
    }
    LabelGeometry other = (LabelGeometry) o;
    return rowWidthDots == other.rowWidthDots
        && rowHeightDots == other.rowHeightDots
        && boxWDots == other.boxWDots
        && boxHDots == other.boxHDots
        && marginDots == other.marginDots
        && Arrays.equals(colXDots, other.colXDots);
  }

  @Override
  public int hashCode() {
    int result = Objects.hash(rowWidthDots, rowHeightDots, boxWDots, boxHDots, marginDots);
    result = 31 * result + Arrays.hashCode(colXDots);
    return result;
  }

  @Override
  public String toString() {
    return "LabelGeometry{"
        + "rowWidthDots=" + rowWidthDots
        + ", rowHeightDots=" + rowHeightDots
        + ", colXDots=" + Arrays.toString(colXDots)
        + ", boxWDots=" + boxWDots
        + ", boxHDots=" + boxHDots
        + ", marginDots=" + marginDots
        + '}';
  }
}
