package id.modefashion.printer.label;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Renders one 2-across (or N-across) roll row of menu-item labels into a 1-bit monochrome
 * {@link BufferedImage} using Java2D and the bundled DejaVu Sans fonts.
 *
 * <p><strong>Pixel encoding contract (for {@code PplaEncoder}):</strong> the returned image has
 * type {@link BufferedImage#TYPE_BYTE_BINARY} with Java's default 1-bit {@code IndexColorModel},
 * where <strong>palette index / raster sample {@code 0} is black</strong> ({@code 0xFF000000}) and
 * <strong>palette index / raster sample {@code 1} is white</strong> ({@code 0xFFFFFFFF}).
 * Antialiasing and fractional font metrics are disabled so every glyph renders as crisp 1-bit ink.
 */
public final class LabelRenderer {
  private static final float HEADER_FONT_PX = 22f;
  private static final float ITEM_FONT_PX = 24f;
  private static final float META_FONT_PX = 22f;
  private static final float NOTE_FONT_PX = 20f;

  private static final int ITEM_MAX_LINES = 2;
  private static final int NOTE_MAX_LINES = 2;

  private static final int MIN_COL_GAP_DOTS = 8;
  private static final int HEADER_BOTTOM_GAP_DOTS = 6;
  private static final int ITEM_LINE_GAP_DOTS = 3;
  private static final int ITEM_BOTTOM_GAP_DOTS = 10;
  private static final int META_BOTTOM_GAP_DOTS = 6;
  private static final int NOTE_LINE_GAP_DOTS = 2;

  private static final String MIDDLE_DOT_SEP = " \u00B7 ";
  private static final String GUEST_PREFIX = "a.n. ";
  private static final String NOTE_PREFIX = "Catatan: ";
  static final String ELLIPSIS = "\u2026";

  private static final Object FONT_LOCK = new Object();
  private static volatile DerivedFonts cachedFonts;

  private static final class DerivedFonts {
    final Font headerFont;
    final Font itemFont;
    final Font unitFont;
    final Font guestFont;
    final Font noteFont;

    DerivedFonts(Font regularBase, Font boldBase) {
      this.headerFont = regularBase.deriveFont(HEADER_FONT_PX);
      this.itemFont = boldBase.deriveFont(ITEM_FONT_PX);
      this.unitFont = boldBase.deriveFont(META_FONT_PX);
      this.guestFont = regularBase.deriveFont(META_FONT_PX);
      this.noteFont = regularBase.deriveFont(NOTE_FONT_PX);
    }
  }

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
   * Renders one roll row into a {@link BufferedImage#TYPE_BYTE_BINARY} image of size
   * {@code geometry.getRowWidthDots()} x {@code geometry.getRowHeightDots()}.
   *
   * <p>Pixel value contract: standard {@code TYPE_BYTE_BINARY} 1-bit palette where sample index
   * {@code 0} = black ({@code 0xFF000000}) and sample index {@code 1} = white ({@code 0xFFFFFFFF}).
   *
   * @param cells    array of labels for this row; {@code null} entries render as blank white cells
   * @param geometry roll-row and sticker-box geometry
   * @return 1-bit monochrome row bitmap ready for PPLA BMP encoding
   */
  public BufferedImage renderRow(LabelData[] cells, LabelGeometry geometry) {
    if (cells == null) {
      throw new IllegalArgumentException("cells must not be null");
    }
    if (geometry == null) {
      throw new IllegalArgumentException("geometry must not be null");
    }
    if (cells.length > geometry.getColumnCount()) {
      throw new IllegalArgumentException(
          "Row has " + cells.length + " cells, but geometry defines only "
              + geometry.getColumnCount() + " columns");
    }

    BufferedImage image =
        new BufferedImage(
            geometry.getRowWidthDots(),
            geometry.getRowHeightDots(),
            BufferedImage.TYPE_BYTE_BINARY);

    Graphics2D g2 = image.createGraphics();
    try {
      configureGraphics(g2);
      g2.setColor(Color.WHITE);
      g2.fillRect(0, 0, geometry.getRowWidthDots(), geometry.getRowHeightDots());

      for (int i = 0; i < cells.length; i++) {
        LabelData label = cells[i];
        if (label == null) {
          continue;
        }
        int colX = geometry.getColX(i);
        Graphics2D cellG2 = (Graphics2D) g2.create();
        try {
          configureGraphics(cellG2);
          cellG2.setClip(colX, 0, geometry.getBoxWDots(), geometry.getBoxHDots());
          cellG2.setColor(Color.BLACK);
          renderCell(cellG2, label, colX, geometry);
        } finally {
          cellG2.dispose();
        }
      }
    } finally {
      g2.dispose();
    }
    return image;
  }

  private static void configureGraphics(Graphics2D g2) {
    g2.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_OFF);
    g2.setRenderingHint(
        RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
  }

  private void renderCell(Graphics2D g2, LabelData label, int colX, LabelGeometry geometry) {
    DerivedFonts fonts = fonts();
    int margin = geometry.getMarginDots();
    int leftX = colX + margin;
    int rightX = colX + geometry.getBoxWDots() - margin;
    int usableWidth = rightX - leftX;
    int y = margin;

    // 1. Header line: "station · time" left, "orderRef" right (22 px plain).
    String headerLeft = formatHeaderLeft(label.getStation(), label.getTime());
    String headerRight = trimToNull(label.getOrderRef());
    if (headerLeft != null || headerRight != null) {
      int lineHeight =
          drawTwoSideLine(
              g2,
              fonts.headerFont,
              headerLeft,
              fonts.headerFont,
              headerRight,
              leftX,
              rightX,
              y,
              usableWidth);
      y += lineHeight + HEADER_BOTTOM_GAP_DOTS;
    }

    // 2. Item name: bold 24 px, word-wrapped, max 2 lines then "…".
    String itemName = trimToNull(label.getItemName());
    if (itemName != null) {
      g2.setFont(fonts.itemFont);
      FontMetrics fmItem = g2.getFontMetrics(fonts.itemFont);
      List<String> itemLines = wrapText(itemName, fmItem, usableWidth, ITEM_MAX_LINES);
      for (int i = 0; i < itemLines.size(); i++) {
        g2.drawString(itemLines.get(i), leftX, y + fmItem.getAscent());
        y += fmItem.getHeight();
        if (i + 1 < itemLines.size()) {
          y += ITEM_LINE_GAP_DOTS;
        }
      }
      y += ITEM_BOTTOM_GAP_DOTS;
    }

    // 3. Unit (bold 22 px left) and "a.n. <guest>" (plain 22 px right).
    String unitText = trimToNull(label.getUnit());
    String guestTrimmed = trimToNull(label.getGuest());
    String guestText = guestTrimmed == null ? null : GUEST_PREFIX + guestTrimmed;
    if (unitText != null || guestText != null) {
      int lineHeight =
          drawTwoSideLine(
              g2,
              fonts.unitFont,
              unitText,
              fonts.guestFont,
              guestText,
              leftX,
              rightX,
              y,
              usableWidth);
      y += lineHeight + META_BOTTOM_GAP_DOTS;
    }

    // 4. Note: "Catatan: <note>" (plain 20 px, max 2 lines then "…").
    String noteTrimmed = trimToNull(label.getNote());
    if (noteTrimmed != null) {
      g2.setFont(fonts.noteFont);
      FontMetrics fmNote = g2.getFontMetrics(fonts.noteFont);
      List<String> noteLines =
          wrapText(NOTE_PREFIX + noteTrimmed, fmNote, usableWidth, NOTE_MAX_LINES);
      for (int i = 0; i < noteLines.size(); i++) {
        g2.drawString(noteLines.get(i), leftX, y + fmNote.getAscent());
        y += fmNote.getHeight();
        if (i + 1 < noteLines.size()) {
          y += NOTE_LINE_GAP_DOTS;
        }
      }
    }
  }

  private static int drawTwoSideLine(
      Graphics2D g2,
      Font leftFont,
      String leftText,
      Font rightFont,
      String rightText,
      int leftX,
      int rightX,
      int y,
      int usableWidth) {
    FontMetrics fmLeft = g2.getFontMetrics(leftFont);
    FontMetrics fmRight = g2.getFontMetrics(rightFont);

    String[] resolved =
        resolveTwoSideTexts(leftText, fmLeft, rightText, fmRight, usableWidth, MIN_COL_GAP_DOTS);
    String drawLeft = resolved[0];
    String drawRight = resolved[1];

    int ascent = Math.max(fmLeft.getAscent(), fmRight.getAscent());
    int height = Math.max(fmLeft.getHeight(), fmRight.getHeight());
    int baselineY = y + ascent;

    if (drawLeft != null) {
      g2.setFont(leftFont);
      g2.drawString(drawLeft, leftX, baselineY);
    }
    if (drawRight != null) {
      g2.setFont(rightFont);
      int rw = fmRight.stringWidth(drawRight);
      g2.drawString(drawRight, rightX - rw, baselineY);
    }
    return height;
  }

  /**
   * Resolves left and right strings for a single line, ellipsizing the right side if the two sides
   * would collide within {@code minGap}.
   */
  static String[] resolveTwoSideTexts(
      String leftText,
      FontMetrics fmLeft,
      String rightText,
      FontMetrics fmRight,
      int usableWidth,
      int minGap) {
    String left = leftText;
    String right = rightText;

    if (left != null && right != null) {
      if (fmLeft.stringWidth(left) > usableWidth) {
        left = ellipsize(left, fmLeft, usableWidth);
      }
      int leftWidth = fmLeft.stringWidth(left);
      int availableRight = usableWidth - leftWidth - minGap;
      if (fmRight.stringWidth(right) > availableRight) {
        if (availableRight >= fmRight.stringWidth(ELLIPSIS)) {
          right = ellipsize(right, fmRight, availableRight);
        } else {
          right = null;
        }
      }
    } else if (left != null) {
      if (fmLeft.stringWidth(left) > usableWidth) {
        left = ellipsize(left, fmLeft, usableWidth);
      }
    } else if (right != null) {
      if (fmRight.stringWidth(right) > usableWidth) {
        right = ellipsize(right, fmRight, usableWidth);
      }
    }
    return new String[] {left, right};
  }

  static String formatHeaderLeft(String station, String time) {
    String s = trimToNull(station);
    String t = trimToNull(time);
    if (s != null && t != null) {
      return s + MIDDLE_DOT_SEP + t;
    }
    return s != null ? s : t;
  }

  static String ellipsize(String text, FontMetrics fm, int maxWidth) {
    if (text == null || fm.stringWidth(text) <= maxWidth) {
      return text;
    }
    if (fm.stringWidth(ELLIPSIS) > maxWidth) {
      return "";
    }
    int end = text.length();
    while (end > 0) {
      String candidate = rtrim(text.substring(0, end)) + ELLIPSIS;
      if (fm.stringWidth(candidate) <= maxWidth) {
        return candidate;
      }
      int cp = text.codePointBefore(end);
      end -= Character.charCount(cp);
    }
    return ELLIPSIS;
  }

  static List<String> wrapText(String text, FontMetrics fm, int maxWidth, int maxLines) {
    if (text == null || maxLines <= 0) {
      return Collections.emptyList();
    }
    String trimmed = text.trim();
    if (trimmed.isEmpty()) {
      return Collections.emptyList();
    }

    String[] words = trimmed.split("\\s+");
    List<String> lines = new ArrayList<String>();
    String cur = "";

    for (String word : words) {
      String trial = cur.isEmpty() ? word : cur + " " + word;
      if (fm.stringWidth(trial) <= maxWidth) {
        cur = trial;
      } else {
        if (!cur.isEmpty()) {
          lines.add(cur);
          cur = "";
        }
        if (fm.stringWidth(word) <= maxWidth) {
          cur = word;
        } else {
          // Single word wider than maxWidth: break by Unicode code points (never splitting
          // UTF-16 surrogate pairs).
          StringBuilder piece = new StringBuilder();
          for (int i = 0; i < word.length(); ) {
            int cp = word.codePointAt(i);
            int charCount = Character.charCount(cp);
            String token = word.substring(i, i + charCount);
            String next = piece.toString() + token;
            if (fm.stringWidth(next) <= maxWidth) {
              piece.append(token);
            } else {
              if (piece.length() > 0) {
                lines.add(piece.toString());
                piece.setLength(0);
              }
              piece.append(token);
            }
            i += charCount;
          }
          cur = piece.toString();
        }
      }
    }
    if (!cur.isEmpty()) {
      lines.add(cur);
    }

    if (lines.size() > maxLines) {
      List<String> bounded = new ArrayList<String>(maxLines);
      for (int i = 0; i < maxLines - 1; i++) {
        bounded.add(lines.get(i));
      }
      StringBuilder remainder = new StringBuilder();
      for (int i = maxLines - 1; i < lines.size(); i++) {
        if (remainder.length() > 0) {
          remainder.append(' ');
        }
        remainder.append(lines.get(i));
      }
      bounded.add(ellipsize(remainder.toString(), fm, maxWidth));
      return bounded;
    }
    return lines;
  }

  private static String trimToNull(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    return trimmed.isEmpty() ? null : trimmed;
  }

  private static String rtrim(String value) {
    int end = value.length();
    while (end > 0 && Character.isWhitespace(value.charAt(end - 1))) {
      end--;
    }
    return value.substring(0, end);
  }
}
