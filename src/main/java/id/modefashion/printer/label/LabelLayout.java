package id.modefashion.printer.label;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Lays out a flat list of labels into roll rows filled left-to-right, then top-to-bottom.
 */
public final class LabelLayout {
  private LabelLayout() {}

  /**
   * Splits {@code labels} into rows of {@code columns} cells, filled left-to-right then down.
   * When {@code labels.size()} is not a multiple of {@code columns}, trailing cells in the last
   * row are {@code null}.
   *
   * @param labels  ordered list of labels (must not be {@code null})
   * @param columns number of stickers per roll row (must be &gt; 0)
   * @return unmodifiable list of row arrays, each of length {@code columns}
   */
  public static List<LabelData[]> rows(List<LabelData> labels, int columns) {
    if (labels == null) {
      throw new IllegalArgumentException("labels must not be null");
    }
    if (columns <= 0) {
      throw new IllegalArgumentException("columns must be > 0, got " + columns);
    }
    if (labels.isEmpty()) {
      return Collections.emptyList();
    }

    int rowCount = (labels.size() + columns - 1) / columns;
    List<LabelData[]> result = new ArrayList<LabelData[]>(rowCount);
    int idx = 0;
    for (int r = 0; r < rowCount; r++) {
      LabelData[] row = new LabelData[columns];
      for (int c = 0; c < columns && idx < labels.size(); c++) {
        row[c] = labels.get(idx++);
      }
      result.add(row);
    }
    return Collections.unmodifiableList(result);
  }
}
