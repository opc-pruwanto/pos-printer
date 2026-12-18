package id.modefashion.printer.label;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Renders the PD1 calibration ring pattern for one roll row into a 1-bit monochrome
 * {@link BufferedImage} ({@link BufferedImage#TYPE_BYTE_BINARY}, sample {@code 0} = black,
 * sample {@code 1} = white).
 *
 * <p>Mirrors {@code render_pc1_calib_2up()} in the hardware spike ({@code gen_spike_files.py}):
 * for each sticker box, draws nested 1-dot rectangles at insets {@code -1, 0, 1, 2} mm
 * (8 dots/mm by default; {@code -1} mm is 1 mm outside the assumed box, clipped strictly to that
 * column's half of the row and the image bounds), prints each ring's inset number on every drawn
 * side, and draws a large {@code "L"} / {@code "R"} marker in the centre.
 */
public final class CalibrationPattern {
  private static final int[] PD1_INSETS_MM = new int[] {-1, 0, 1, 2};
  private static final float RING_LABEL_FONT_PX = 10f;
  private static final float CENTER_FONT_PX = 64f;
  private static final float CAPTION_FONT_PX = 12f;

  private static final Object FONT_LOCK = new Object();
  private static volatile DerivedFonts cachedFonts;

  private static final class DerivedFonts {
    final Font ringLabelFont;
    final Font centerFont;
    final Font captionFont;

    DerivedFonts(Font regularBase, Font boldBase) {
      this.ringLabelFont = boldBase.deriveFont(RING_LABEL_FONT_PX);
      this.centerFont = boldBase.deriveFont(CENTER_FONT_PX);
      this.captionFont = regularBase.deriveFont(CAPTION_FONT_PX);
    }
  }

  private CalibrationPattern() {}

  private static DerivedFonts fonts() {
    DerivedFonts loaded = cachedFonts;
    if (loaded != null) {
      return loaded;
    }
    synchronized (FONT_LOCK) {
      loaded = cachedFonts;
      if (loaded == null) {
        loaded = new DerivedFonts(BundledFonts.regular(), BundledFonts.bold());
        cachedFonts = loaded;
      }
      return loaded;
    }
  }

  /**
   * Returns the top padding in dots added above the sticker box (1 mm, i.e. {@code dotsPerMm},
   * matching PD1's 8-dot top pad at 203 dpi) so the top {@code -1 mm} ring and its label are
   * drawn. Because PPLA {@code 1Y} anchors the bottom-left corner of the BMP and bottom padding is
   * 0, the sticker box ({@code 0 mm} ring) lands at the exact same physical coordinate as label
   * rows encoded with the same {@code lift.mm}.
   */
  public static int topPadDots(int dotsPerMm) {
    if (dotsPerMm <= 0) {
      throw new IllegalArgumentException("dotsPerMm must be > 0, got " + dotsPerMm);
    }
    return dotsPerMm;
  }

  /** Returns the ring inset values in millimetres ({@code -1, 0, 1, 2}). */
  public static int[] insetsMm() {
    return PD1_INSETS_MM.clone();
  }

  /**
   * Computes inclusive {@code [halfX0, halfX1]} X bounds for each column inside the row image,
   * matching {@code column_half_bounds()} in the hardware spike.
   */
  public static int[][] columnHalfBounds(LabelGeometry geometry) {
    if (geometry == null) {
      throw new IllegalArgumentException("geometry must not be null");
    }
    int cols = geometry.getColumnCount();
    int[] colX = geometry.getColXDots();
    int boxW = geometry.getBoxWDots();
    int rowW = geometry.getRowWidthDots();

    int[][] bounds = new int[cols][2];
    for (int i = 0; i < cols; i++) {
      int halfX0 =
          (i == 0) ? 0 : ((colX[i - 1] + boxW - 1 + colX[i]) / 2) + 1;
      int halfX1 =
          (i == cols - 1) ? (rowW - 1) : ((colX[i] + boxW - 1 + colX[i + 1]) / 2);
      bounds[i][0] = halfX0;
      bounds[i][1] = halfX1;
    }
    return bounds;
  }

  /** Renders one calibration row for {@code geometry} at the default 8 dots/mm (203 dpi). */
  public static BufferedImage render(LabelGeometry geometry) {
    return render(geometry, PplaEncoder.DEFAULT_DOTS_PER_MM);
  }

  /**
   * Renders one calibration row of size {@code geometry.getRowWidthDots()} x
   * {@code (geometry.getBoxHDots() + topPadDots(dotsPerMm))} at {@code dotsPerMm}.
   *
   * <p>Matches the spike's PD1 layout: padded 1 mm ({@code dotsPerMm}) at the top only with 0
   * bottom pad, so the top {@code -1 mm} ring is drawn while PPLA bottom-left {@code 1Y} placement
   * keeps the {@code 0 mm} sticker box at the exact same physical lift as label rows.
   */
  public static BufferedImage render(LabelGeometry geometry, int dotsPerMm) {
    if (geometry == null) {
      throw new IllegalArgumentException("geometry must not be null");
    }
    int topPad = topPadDots(dotsPerMm);
    DerivedFonts fonts = fonts();

    int imgW = geometry.getRowWidthDots();
    int boxW = geometry.getBoxWDots();
    int boxH = geometry.getBoxHDots();
    int imgH = boxH + topPad;
    int[] colX = geometry.getColXDots();
    int[][] halves = columnHalfBounds(geometry);
    int nRings = PD1_INSETS_MM.length;

    BufferedImage image = new BufferedImage(imgW, imgH, BufferedImage.TYPE_BYTE_BINARY);
    Graphics2D g2 = image.createGraphics();
    try {
      configureGraphics(g2);
      g2.setColor(Color.WHITE);
      g2.fillRect(0, 0, imgW, imgH);

      for (int colIdx = 0; colIdx < colX.length; colIdx++) {
        int bx0 = colX[colIdx];
        int bx1 = bx0 + boxW - 1;
        int by0 = topPad;
        int by1 = topPad + boxH - 1;
        int halfX0 = halves[colIdx][0];
        int halfX1 = halves[colIdx][1];

        int cx = (bx0 + bx1) / 2;
        int cy = (by0 + by1) / 2;
        String colLabel = columnLabel(colIdx, colX.length);

        Graphics2D colG = (Graphics2D) g2.create();
        try {
          configureGraphics(colG);
          colG.setClip(halfX0, 0, halfX1 - halfX0 + 1, imgH);
          colG.setColor(Color.BLACK);

          List<LabelOp> labelOps = new ArrayList<LabelOp>();

          // Pass 1: draw all ring lines clipped strictly to this column's half & image bounds.
          for (int idx = 0; idx < nRings; idx++) {
            int insetMm = PD1_INSETS_MM[idx];
            int delta = insetMm * dotsPerMm;
            int rx0 = bx0 + delta;
            int rx1 = bx1 - delta;
            int ry0 = by0 + delta;
            int ry1 = by1 - delta;
            if (rx0 >= rx1 || ry0 >= ry1) {
              continue;
            }

            int cx0 = Math.max(rx0, halfX0);
            int cx1 = Math.min(rx1, halfX1);
            int cy0 = Math.max(ry0, 0);
            int cy1 = Math.min(ry1, imgH - 1);
            String numStr = Integer.toString(insetMm);

            // Staggered positions along each side so consecutive numbers never collide
            // and stay clear of perpendicular lines (mirrors gen_spike_files.py).
            int lxHoriz = cx - (nRings - 1) * 15 + idx * 30;
            int lyVert = cy - (nRings - 1) * 12 + idx * 24;

            if (ry0 >= 0 && ry0 < imgH && cx0 <= cx1) {
              colG.drawLine(cx0, ry0, cx1, ry0);
              labelOps.add(
                  new LabelOp(
                      lxHoriz,
                      ry0,
                      numStr,
                      halfX0,
                      Math.max(0, ry0 - 7),
                      halfX1,
                      Math.min(imgH - 1, ry0 + 7)));
            }
            if (ry1 >= 0 && ry1 < imgH && cx0 <= cx1) {
              colG.drawLine(cx0, ry1, cx1, ry1);
              labelOps.add(
                  new LabelOp(
                      lxHoriz,
                      ry1,
                      numStr,
                      halfX0,
                      Math.max(0, ry1 - 7),
                      halfX1,
                      Math.min(imgH - 1, ry1 + 7)));
            }
            if (rx0 >= halfX0 && rx0 <= halfX1 && cy0 <= cy1) {
              colG.drawLine(rx0, cy0, rx0, cy1);
              labelOps.add(
                  new LabelOp(
                      rx0,
                      lyVert,
                      numStr,
                      Math.max(halfX0, rx0 - 7),
                      0,
                      Math.min(halfX1, rx0 + 7),
                      imgH - 1));
            }
            if (rx1 >= halfX0 && rx1 <= halfX1 && cy0 <= cy1) {
              colG.drawLine(rx1, cy0, rx1, cy1);
              labelOps.add(
                  new LabelOp(
                      rx1,
                      lyVert,
                      numStr,
                      Math.max(halfX0, rx1 - 7),
                      0,
                      Math.min(halfX1, rx1 + 7),
                      imgH - 1));
            }
          }

          // Pass 2: draw inset numbers on top of the lines (tight white box breaks only its line).
          for (LabelOp op : labelOps) {
            drawTextClampedBoxed(
                colG,
                op.targetCx,
                op.targetCy,
                op.text,
                fonts.ringLabelFont,
                op.minX,
                op.minY,
                op.maxX,
                op.maxY,
                1);
          }

          // Pass 3: big L / R marker in the centre + compact caption.
          colG.setColor(Color.BLACK);
          drawTextCentered(colG, cx, cy - 10, colLabel, fonts.centerFont);
          drawTextCentered(
              colG,
              cx,
              cy + 44,
              "PD1 inset mm (0=" + boxW + "x" + boxH + ")",
              fonts.captionFont);
        } finally {
          colG.dispose();
        }
      }
    } finally {
      g2.dispose();
    }

    return image;
  }

  private static String columnLabel(int colIdx, int columnCount) {
    if (columnCount == 2) {
      return colIdx == 0 ? "L" : "R";
    }
    return Integer.toString(colIdx + 1);
  }

  private static void configureGraphics(Graphics2D g2) {
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g2.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
  }

  /**
   * Draws black text centered near {@code (targetCx, targetCy)} on a tight white pad box, clamped
   * strictly inside inclusive {@code [minX..maxX] x [minY..maxY]}. Mirrors
   * {@code _draw_text_clamped_boxed()} in {@code gen_spike_files.py}.
   */
  private static void drawTextClampedBoxed(
      Graphics2D g2,
      int targetCx,
      int targetCy,
      String text,
      Font font,
      int minX,
      int minY,
      int maxX,
      int maxY,
      int pad) {
    g2.setFont(font);
    GlyphVector gv = font.createGlyphVector(g2.getFontRenderContext(), text);
    Rectangle b = gv.getPixelBounds(null, 0f, 0f);
    int tw = b.width;
    int th = b.height;

    int ix0 = (int) Math.round(targetCx - tw / 2.0);
    int iy0 = (int) Math.round(targetCy - th / 2.0);
    if (ix0 < minX) {
      ix0 = minX;
    }
    if (ix0 + tw - 1 > maxX) {
      ix0 = Math.max(minX, maxX - tw + 1);
    }
    if (iy0 < minY) {
      iy0 = minY;
    }
    if (iy0 + th - 1 > maxY) {
      iy0 = Math.max(minY, maxY - th + 1);
    }

    int px0 = Math.max(minX, ix0 - pad);
    int py0 = Math.max(minY, iy0 - pad);
    int px1 = Math.min(maxX, ix0 + tw - 1 + pad);
    int py1 = Math.min(maxY, iy0 + th - 1 + pad);

    g2.setColor(Color.WHITE);
    g2.fillRect(px0, py0, px1 - px0 + 1, py1 - py0 + 1);
    g2.setColor(Color.BLACK);
    g2.drawString(text, ix0 - b.x, iy0 - b.y);
  }

  private static void drawTextCentered(
      Graphics2D g2, int cx, int cy, String text, Font font) {
    g2.setFont(font);
    GlyphVector gv = font.createGlyphVector(g2.getFontRenderContext(), text);
    Rectangle b = gv.getPixelBounds(null, 0f, 0f);
    int ix0 = (int) Math.round(cx - b.width / 2.0);
    int iy0 = (int) Math.round(cy - b.height / 2.0);
    g2.drawString(text, ix0 - b.x, iy0 - b.y);
  }

  private static final class LabelOp {
    final int targetCx;
    final int targetCy;
    final String text;
    final int minX;
    final int minY;
    final int maxX;
    final int maxY;

    LabelOp(
        int targetCx,
        int targetCy,
        String text,
        int minX,
        int minY,
        int maxX,
        int maxY) {
      this.targetCx = targetCx;
      this.targetCy = targetCy;
      this.text = text;
      this.minX = minX;
      this.minY = minY;
      this.maxX = maxX;
      this.maxY = maxY;
    }
  }
}
