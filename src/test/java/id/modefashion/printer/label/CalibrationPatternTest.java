package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import org.junit.Test;

public class CalibrationPatternTest {

  private static boolean isBlack(BufferedImage img, int x, int y) {
    return img.getRaster().getSample(x, y, 0) == 0;
  }

  private static int countBlackInRect(BufferedImage img, int x0, int y0, int w, int h) {
    Raster raster = img.getRaster();
    int count = 0;
    for (int y = y0; y < y0 + h; y++) {
      for (int x = x0; x < x0 + w; x++) {
        if (raster.getSample(x, y, 0) == 0) {
          count++;
        }
      }
    }
    return count;
  }

  @Test
  public void rendersBinaryImageTopPaddedByDotsPerMmMatchingPd1AndPaletteContract() {
    LabelGeometry geometry = LabelGeometry.defaults();
    int topPad = CalibrationPattern.topPadDots(PplaEncoder.DEFAULT_DOTS_PER_MM);
    assertEquals(8, topPad);

    BufferedImage img = CalibrationPattern.render(geometry);

    assertEquals(688, img.getWidth());
    assertEquals(240 + topPad, img.getHeight()); // 248 dots tall like spike's PD1
    assertEquals(BufferedImage.TYPE_BYTE_BINARY, img.getType());

    // Far top-left corner (0, 0) is outside all rings -> white (sample 1, 0xFFFFFFFF).
    assertEquals(1, img.getRaster().getSample(0, 0, 0));
    assertEquals(0xFFFFFFFF, img.getRGB(0, 0));

    // Ring -1 top-left corner of left box (16 - 8 = 8, 0) -> black (sample 0, 0xFF000000).
    assertEquals(0, img.getRaster().getSample(8, 0, 0));
    assertEquals(0xFF000000, img.getRGB(8, 0));

    // Ring 0 top-left corner of left box (16, topPad = 8) -> black (sample 0, 0xFF000000).
    assertEquals(0, img.getRaster().getSample(16, topPad, 0));
    assertEquals(0xFF000000, img.getRGB(16, topPad));
  }

  @Test
  public void topPadScalesWithDotsPerMm() {
    LabelGeometry geometry = LabelGeometry.defaults();
    int dotsPerMm300 = 12;
    BufferedImage img = CalibrationPattern.render(geometry, dotsPerMm300);

    assertEquals(688, img.getWidth());
    assertEquals(240 + dotsPerMm300, img.getHeight());
    // Ring -1 top line is drawn at y = 0; ring 0 top line is drawn at y = 12.
    assertTrue(isBlack(img, 16 - dotsPerMm300, 0));
    assertTrue(isBlack(img, 16, dotsPerMm300));
  }

  @Test
  public void ringAtInsetZeroTouchesBoxEdgePixelsForBothColumns() {
    LabelGeometry g = LabelGeometry.defaults();
    int topPad = CalibrationPattern.topPadDots(PplaEncoder.DEFAULT_DOTS_PER_MM);
    BufferedImage img = CalibrationPattern.render(g);

    int boxW = g.getBoxWDots();
    int boxH = g.getBoxHDots();
    for (int colIdx = 0; colIdx < g.getColumnCount(); colIdx++) {
      int bx0 = g.getColX(colIdx);
      int bx1 = bx0 + boxW - 1;
      int by0 = topPad;
      int by1 = topPad + boxH - 1;

      // Exact four box corners must be black.
      assertTrue("Col " + colIdx + " top-left corner", isBlack(img, bx0, by0));
      assertTrue("Col " + colIdx + " top-right corner", isBlack(img, bx1, by0));
      assertTrue("Col " + colIdx + " bottom-left corner", isBlack(img, bx0, by1));
      assertTrue("Col " + colIdx + " bottom-right corner", isBlack(img, bx1, by1));

      // Every edge of the inset-0 ring is predominantly black (allowing only the small "0" label).
      int topBlack = countBlackInRect(img, bx0, by0, boxW, 1);
      int bottomBlack = countBlackInRect(img, bx0, by1, boxW, 1);
      int leftBlack = countBlackInRect(img, bx0, by0, 1, boxH);
      int rightBlack = countBlackInRect(img, bx1, by0, 1, boxH);

      assertTrue("Col " + colIdx + " top edge black count: " + topBlack, topBlack > boxW * 85 / 100);
      assertTrue(
          "Col " + colIdx + " bottom edge black count: " + bottomBlack,
          bottomBlack > boxW * 85 / 100);
      assertTrue(
          "Col " + colIdx + " left edge black count: " + leftBlack, leftBlack > boxH * 85 / 100);
      assertTrue(
          "Col " + colIdx + " right edge black count: " + rightBlack, rightBlack > boxH * 85 / 100);
    }
  }

  @Test
  public void innerRingsAndMinusOneTopAndVerticalRingsAreDrawn() {
    LabelGeometry g = LabelGeometry.defaults();
    int topPad = CalibrationPattern.topPadDots(PplaEncoder.DEFAULT_DOTS_PER_MM);
    BufferedImage img = CalibrationPattern.render(g);

    int boxW = g.getBoxWDots();
    int boxH = g.getBoxHDots();
    int imgH = img.getHeight();
    for (int colIdx = 0; colIdx < g.getColumnCount(); colIdx++) {
      int bx0 = g.getColX(colIdx);
      int bx1 = bx0 + boxW - 1;
      int by0 = topPad;
      int by1 = topPad + boxH - 1;

      // Inset 1 mm (8 dots) and 2 mm (16 dots) corners.
      assertTrue(isBlack(img, bx0 + 8, by0 + 8));
      assertTrue(isBlack(img, bx1 - 8, by0 + 8));
      assertTrue(isBlack(img, bx0 + 8, by1 - 8));
      assertTrue(isBlack(img, bx1 - 8, by1 - 8));

      assertTrue(isBlack(img, bx0 + 16, by0 + 16));
      assertTrue(isBlack(img, bx1 - 16, by0 + 16));
      assertTrue(isBlack(img, bx0 + 16, by1 - 16));
      assertTrue(isBlack(img, bx1 - 16, by1 - 16));

      // Inset -1 mm (-8 dots) TOP horizontal line at y = 0 (enabled by top pad, matching PD1).
      int minusOneTop = countBlackInRect(img, bx0 - 8, 0, boxW + 16, 1);
      assertTrue("Col " + colIdx + " -1 top line black count: " + minusOneTop,
          minusOneTop > (boxW + 16) * 85 / 100);

      // Inset -1 mm (-8 dots) left and right vertical lines span full height 0..imgH-1.
      int minusOneLeft = countBlackInRect(img, bx0 - 8, 0, 1, imgH);
      int minusOneRight = countBlackInRect(img, bx1 + 8, 0, 1, imgH);
      assertTrue("Col " + colIdx + " -1 left line", minusOneLeft > imgH * 85 / 100);
      assertTrue("Col " + colIdx + " -1 right line", minusOneRight > imgH * 85 / 100);
    }
  }

  @Test
  public void blackPixelsStayStrictlyWithinEachColumnsHalf() {
    // 1. Default geometry: column halves are [0..343] and [344..687]; the inter-column gutter
    //    around the midpoint (x=338..349) must remain completely white.
    LabelGeometry defaults = LabelGeometry.defaults();
    int[][] halves = CalibrationPattern.columnHalfBounds(defaults);
    assertEquals(0, halves[0][0]);
    assertEquals(343, halves[0][1]);
    assertEquals(344, halves[1][0]);
    assertEquals(687, halves[1][1]);

    BufferedImage defaultImg = CalibrationPattern.render(defaults);
    assertEquals(
        "Gutter around midpoint must stay clear of ink",
        0,
        countBlackInRect(defaultImg, 338, 0, 12, defaultImg.getHeight()));

    // 2. Tight gutter where the -1 mm ring (8 dots outside box) would cross the midpoint:
    //    L box = [16..319], R box = [326..629], midpoint = 322 -> L half [0..322], R half [323..639].
    //    L's would-be -1 right line at x=327 (> 322) and R's would-be -1 left line at x=318 (< 323)
    //    must be omitted so neither column bleeds into the other's half.
    LabelGeometry tightGutter =
        new LabelGeometry(640, 240, new int[] {16, 326}, 304, 240, 12);
    BufferedImage tightImg = CalibrationPattern.render(tightGutter);
    int[][] tightHalves = CalibrationPattern.columnHalfBounds(tightGutter);
    assertEquals(322, tightHalves[0][1]);
    assertEquals(323, tightHalves[1][0]);

    int topPad = CalibrationPattern.topPadDots(PplaEncoder.DEFAULT_DOTS_PER_MM);
    assertEquals(
        "L's -1 mm right edge (x=327) must not bleed into R's half",
        0,
        countBlackInRect(tightImg, 327, topPad + 1, 1, 80));
    assertEquals(
        "R's -1 mm left edge (x=318) must not bleed into L's half",
        0,
        countBlackInRect(tightImg, 318, topPad + 1, 1, 80));
    // And the exact column-half boundary strips outside the ring-0 label band remain clear.
    assertEquals(
        "Gutter outside label band must stay white",
        0,
        countBlackInRect(tightImg, 320, topPad + 1, 6, 80));
  }

  @Test
  public void centerDisplaysDistinctLeftAndRightMarkers() {
    LabelGeometry g = LabelGeometry.defaults();
    int topPad = CalibrationPattern.topPadDots(PplaEncoder.DEFAULT_DOTS_PER_MM);
    BufferedImage img = CalibrationPattern.render(g);

    // Center 100x80 region of each box holds the big "L" / "R" glyph.
    int leftCenterX = g.getColX(0) + g.getBoxWDots() / 2 - 50;
    int rightCenterX = g.getColX(1) + g.getBoxWDots() / 2 - 50;
    int centerY = topPad + g.getBoxHDots() / 2 - 50;

    int leftInk = countBlackInRect(img, leftCenterX, centerY, 100, 80);
    int rightInk = countBlackInRect(img, rightCenterX, centerY, 100, 80);
    assertTrue("Expected big 'L' marker ink, got " + leftInk, leftInk > 400);
    assertTrue("Expected big 'R' marker ink, got " + rightInk, rightInk > 400);

    // "L" and "R" bitmaps must differ.
    boolean anyDiff = false;
    for (int dy = 0; dy < 80 && !anyDiff; dy++) {
      for (int dx = 0; dx < 100; dx++) {
        if (isBlack(img, leftCenterX + dx, centerY + dy)
            != isBlack(img, rightCenterX + dx, centerY + dy)) {
          anyDiff = true;
          break;
        }
      }
    }
    assertTrue("Left and right center markers should differ ('L' vs 'R')", anyDiff);
    assertFalse("Sanity check: white pixel exists in center margin", isBlack(img, leftCenterX, centerY));
  }
}
