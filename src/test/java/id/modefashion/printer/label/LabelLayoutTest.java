package id.modefashion.printer.label;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class LabelLayoutTest {

  private static LabelData sampleLabel(int index, int total) {
    return new LabelData(
        "BAR",
        "14:32",
        "Meja 12",
        "ES KOPI SUSU",
        index + "/" + total,
        "Budi",
        "less ice");
  }

  private static List<LabelData> makeLabels(int count) {
    List<LabelData> list = new ArrayList<LabelData>(count);
    for (int i = 1; i <= count; i++) {
      list.add(sampleLabel(i, count));
    }
    return list;
  }

  @Test
  public void singleLabelLeavesRightCellNull() {
    List<LabelData> labels = makeLabels(1);
    List<LabelData[]> rows = LabelLayout.rows(labels, 2);

    assertEquals(1, rows.size());
    assertEquals(2, rows.get(0).length);
    assertSame(labels.get(0), rows.get(0)[0]);
    assertNull(rows.get(0)[1]);
  }

  @Test
  public void twoLabelsFillOneRowLeftToRight() {
    List<LabelData> labels = makeLabels(2);
    List<LabelData[]> rows = LabelLayout.rows(labels, 2);

    assertEquals(1, rows.size());
    assertSame(labels.get(0), rows.get(0)[0]);
    assertSame(labels.get(1), rows.get(0)[1]);
  }

  @Test
  public void threeLabelsFillTwoRowsWithNullLastRightCell() {
    List<LabelData> labels = makeLabels(3);
    List<LabelData[]> rows = LabelLayout.rows(labels, 2);

    assertEquals(2, rows.size());
    assertSame(labels.get(0), rows.get(0)[0]);
    assertSame(labels.get(1), rows.get(0)[1]);
    assertSame(labels.get(2), rows.get(1)[0]);
    assertNull(rows.get(1)[1]);
  }

  @Test
  public void fortyLabelsFillTwentyFullRowsInOrder() {
    List<LabelData> labels = makeLabels(40);
    List<LabelData[]> rows = LabelLayout.rows(labels, 2);

    assertEquals(20, rows.size());
    for (int r = 0; r < 20; r++) {
      assertEquals(2, rows.get(r).length);
      assertSame(labels.get(r * 2), rows.get(r)[0]);
      assertSame(labels.get(r * 2 + 1), rows.get(r)[1]);
    }
  }

  @Test
  public void emptyListProducesNoRows() {
    List<LabelData[]> rows = LabelLayout.rows(Collections.<LabelData>emptyList(), 2);
    assertTrue(rows.isEmpty());
  }

  @Test
  public void supportsArbitraryColumnCounts() {
    List<LabelData> labels = makeLabels(4);
    List<LabelData[]> rows = LabelLayout.rows(labels, 3);

    assertEquals(2, rows.size());
    assertSame(labels.get(0), rows.get(0)[0]);
    assertSame(labels.get(1), rows.get(0)[1]);
    assertSame(labels.get(2), rows.get(0)[2]);
    assertSame(labels.get(3), rows.get(1)[0]);
    assertNull(rows.get(1)[1]);
    assertNull(rows.get(1)[2]);
  }

  @Test(expected = IllegalArgumentException.class)
  public void rejectsZeroColumns() {
    LabelLayout.rows(makeLabels(1), 0);
  }

  @Test(expected = IllegalArgumentException.class)
  public void rejectsNullLabels() {
    LabelLayout.rows(null, 2);
  }

  @Test(expected = IllegalArgumentException.class)
  public void labelDataRequiresNonBlankItemName() {
    new LabelData("BAR", "14:32", "Meja 12", "   ", "1/1", null, null);
  }

  @Test(expected = IllegalArgumentException.class)
  public void labelDataRequiresNonBlankUnit() {
    new LabelData("BAR", "14:32", "Meja 12", "KOPI", null, null, null);
  }

  @Test
  public void labelGeometryDefaultsMatchHardwareProvenValues() {
    LabelGeometry g = LabelGeometry.defaults();
    assertEquals(688, g.getRowWidthDots());
    assertEquals(240, g.getRowHeightDots());
    assertArrayEquals(new int[] {16, 368}, g.getColXDots());
    assertEquals(304, g.getBoxWDots());
    assertEquals(240, g.getBoxHDots());
    assertEquals(12, g.getMarginDots());

    // Mutating returned array does not affect geometry.
    int[] cols = g.getColXDots();
    cols[0] = 999;
    assertArrayEquals(new int[] {16, 368}, g.getColXDots());
  }

  @Test(expected = IllegalArgumentException.class)
  public void labelGeometryRejectsOverlappingBoxes() {
    new LabelGeometry(688, 240, new int[] {16, 300}, 304, 240, 12);
  }
}
