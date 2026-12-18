package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.Test;

public class LabelRendererTest {

  private final LabelRenderer renderer = new LabelRenderer();
  private final LabelGeometry geometry = LabelGeometry.defaults();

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

  private static int firstBlackYInRect(BufferedImage img, int x0, int y0, int w, int h) {
    Raster raster = img.getRaster();
    for (int y = y0; y < y0 + h; y++) {
      for (int x = x0; x < x0 + w; x++) {
        if (raster.getSample(x, y, 0) == 0) {
          return y;
        }
      }
    }
    return -1;
  }

  private static int lastBlackYInRect(BufferedImage img, int x0, int y0, int w, int h) {
    Raster raster = img.getRaster();
    for (int y = y0 + h - 1; y >= y0; y--) {
      for (int x = x0; x < x0 + w; x++) {
        if (raster.getSample(x, y, 0) == 0) {
          return y;
        }
      }
    }
    return -1;
  }

  private static void assertNoBlackOutsideBoxes(BufferedImage img, LabelGeometry g) {
    int w = img.getWidth();
    int h = img.getHeight();
    int[] cols = g.getColXDots();
    int boxW = g.getBoxWDots();
    int boxH = g.getBoxHDots();
    Raster raster = img.getRaster();

    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        if (raster.getSample(x, y, 0) == 0) {
          boolean inAnyBox = false;
          if (y < boxH) {
            for (int colX : cols) {
              if (x >= colX && x < colX + boxW) {
                inAnyBox = true;
                break;
              }
            }
          }
          assertTrue(
              "Found black pixel outside sticker boxes at (" + x + ", " + y + ")",
              inAnyBox);
        }
      }
    }
  }

  private static FontMetrics metricsFor(BufferedImage probe, Font font) {
    Graphics2D g2 = probe.createGraphics();
    try {
      g2.setRenderingHint(
          RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
      g2.setRenderingHint(
          RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
      return g2.getFontMetrics(font);
    } finally {
      g2.dispose();
    }
  }

  @Test
  public void rendersBinaryImageWithExpectedDimensionsAndPaletteContract() {
    LabelData[] row =
        new LabelData[] {
          LabelPreviewDump.pd2SampleLabel("1/3"),
          LabelPreviewDump.pd2SampleLabel("2/3")
        };

    BufferedImage img = renderer.renderRow(row, geometry);

    assertEquals(688, img.getWidth());
    assertEquals(240, img.getHeight());
    assertEquals(BufferedImage.TYPE_BYTE_BINARY, img.getType());

    // Corner (0, 0) is outside both boxes -> white (sample 1, RGB 0xFFFFFFFF).
    assertEquals(1, img.getRaster().getSample(0, 0, 0));
    assertEquals(0xFFFFFFFF, img.getRGB(0, 0));

    // Verify at least one black pixel has sample 0 and RGB 0xFF000000.
    boolean sawBlack = false;
    for (int y = 0; y < img.getHeight() && !sawBlack; y++) {
      for (int x = 0; x < img.getWidth(); x++) {
        if (isBlack(img, x, y)) {
          assertEquals(0xFF000000, img.getRGB(x, y));
          sawBlack = true;
          break;
        }
      }
    }
    assertTrue("Rendered label row must contain black text pixels", sawBlack);
    assertNoBlackOutsideBoxes(img, geometry);

    // Both boxes have ink.
    assertTrue(countBlackInRect(img, 16, 0, 304, 240) > 1000);
    assertTrue(countBlackInRect(img, 368, 0, 304, 240) > 1000);
  }

  @Test
  public void nullRightCellIsCompletelyWhite() {
    LabelData[] row = new LabelData[] {LabelPreviewDump.pd2SampleLabel("3/3"), null};
    BufferedImage img = renderer.renderRow(row, geometry);

    assertNoBlackOutsideBoxes(img, geometry);
    assertTrue(countBlackInRect(img, 16, 0, 304, 240) > 1000);
    assertEquals(0, countBlackInRect(img, 368, 0, 304, 240));
  }

  @Test
  public void longItemNameAndNoteWrapToMaxTwoLinesWithEllipsis() throws Exception {
    BufferedImage probe = new BufferedImage(10, 10, BufferedImage.TYPE_BYTE_BINARY);
    Font regular =
        Font.createFont(
            Font.TRUETYPE_FONT, LabelRenderer.class.getResourceAsStream("/fonts/DejaVuSans.ttf"));
    Font bold =
        Font.createFont(
            Font.TRUETYPE_FONT,
            LabelRenderer.class.getResourceAsStream("/fonts/DejaVuSans-Bold.ttf"));

    int usable = geometry.getBoxWDots() - 2 * geometry.getMarginDots();
    FontMetrics fmItem = metricsFor(probe, bold.deriveFont(24f));
    String longItem =
        "ES KOPI SUSU GULA AREN SPECIAL EXTRA CREAMY WITH CARAMEL DRIZZLE AND WHIPPED CREAM LARGE";
    List<String> itemLines = LabelRenderer.wrapText(longItem, fmItem, usable, 2);

    assertEquals(2, itemLines.size());
    assertTrue(
        "Second item line should end with ellipsis: " + itemLines.get(1),
        itemLines.get(1).endsWith(LabelRenderer.ELLIPSIS));
    for (String line : itemLines) {
      assertTrue(
          "Wrapped item line exceeds usable width: " + line,
          fmItem.stringWidth(line) <= usable);
    }

    FontMetrics fmNote = metricsFor(probe, regular.deriveFont(20f));
    String longNote =
        "Catatan: less ice, no sugar, pisah gula aren ya kak, tolong sedotan dua dan tisu ekstra banyak banget";
    List<String> noteLines = LabelRenderer.wrapText(longNote, fmNote, usable, 2);

    assertEquals(2, noteLines.size());
    assertTrue(
        "Second note line should end with ellipsis: " + noteLines.get(1),
        noteLines.get(1).endsWith(LabelRenderer.ELLIPSIS));
    for (String line : noteLines) {
      assertTrue(
          "Wrapped note line exceeds usable width: " + line,
          fmNote.stringWidth(line) <= usable);
    }

    // Also test an unbroken long token (no spaces) wraps to 2 lines with ellipsis.
    String unbroken =
        "SUPERLONGUNBROKENWORDWITHOUTANYSPACESATALL1234567890ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    List<String> unbrokenLines = LabelRenderer.wrapText(unbroken, fmItem, usable, 2);
    assertEquals(2, unbrokenLines.size());
    assertTrue(unbrokenLines.get(1).endsWith(LabelRenderer.ELLIPSIS));
    for (String line : unbrokenLines) {
      assertTrue(fmItem.stringWidth(line) <= usable);
    }

    // Full row render with extreme overflow text has zero bleed outside boxes.
    LabelData extreme =
        new LabelData(
            "BARISTA_LONG_STATION",
            "14:32",
            "Meja Very Long Order Reference 999",
            longItem,
            "10/40",
            "Alexander Bartholomew Superlongname",
            unbroken);
    BufferedImage img = renderer.renderRow(new LabelData[] {extreme, extreme}, geometry);
    assertNoBlackOutsideBoxes(img, geometry);
  }

  @Test
  public void headerFormattingHandlesPartialFields() {
    assertEquals("BAR \u00B7 14:32", LabelRenderer.formatHeaderLeft("BAR", "14:32"));
    assertEquals("BAR", LabelRenderer.formatHeaderLeft("BAR", null));
    assertEquals("BAR", LabelRenderer.formatHeaderLeft(" BAR ", "  "));
    assertEquals("14:32", LabelRenderer.formatHeaderLeft(null, "14:32"));
    assertEquals(null, LabelRenderer.formatHeaderLeft(null, ""));
  }

  @Test(expected = IllegalArgumentException.class)
  public void rejectsMoreCellsThanColumns() {
    LabelData sample = LabelPreviewDump.pd2SampleLabel("1/3");
    renderer.renderRow(new LabelData[] {sample, sample, sample}, geometry);
  }

  @Test
  public void collidingLeftAndRightEllipsizesRightSide() throws Exception {
    BufferedImage probe = new BufferedImage(10, 10, BufferedImage.TYPE_BYTE_BINARY);
    Font regular =
        Font.createFont(
                Font.TRUETYPE_FONT,
                LabelRenderer.class.getResourceAsStream("/fonts/DejaVuSans.ttf"))
            .deriveFont(22f);
    FontMetrics fm = metricsFor(probe, regular);

    int usable = geometry.getBoxWDots() - 2 * geometry.getMarginDots();
    String left = "KITCHEN BAR · 14:32";
    String right = "Meja VIP Teras Lantai 2";
    assertTrue(fm.stringWidth(left) + 8 + fm.stringWidth(right) > usable);

    String[] resolved = LabelRenderer.resolveTwoSideTexts(left, fm, right, fm, usable, 8);
    assertEquals(left, resolved[0]);
    assertNotNull(resolved[1]);
    assertTrue(
        "Colliding right text must be ellipsized: " + resolved[1],
        resolved[1].endsWith(LabelRenderer.ELLIPSIS));
    assertTrue(
        "Resolved left + gap + right must fit within usable width",
        fm.stringWidth(resolved[0]) + 8 + fm.stringWidth(resolved[1]) <= usable);
  }

  @Test
  public void missingOptionalFieldsSkipLinesAndMoveContentUp() {
    LabelData full = LabelPreviewDump.pd2SampleLabel("1/3");
    LabelData noGuestNoNote =
        new LabelData(
            "BAR",
            "14:32",
            "Meja 12",
            "ES KOPI SUSU GULA AREN (LARGE)",
            "1/3",
            null,
            null);
    LabelData noHeaderNoGuestNoNote =
        new LabelData(null, null, null, "ES KOPI SUSU GULA AREN (LARGE)", "1/3", null, null);
    LabelData blankStrings =
        new LabelData("   ", "", "  ", "ES KOPI SUSU GULA AREN (LARGE)", "1/3", " ", "");

    BufferedImage fullImg = renderer.renderRow(new LabelData[] {full, null}, geometry);
    BufferedImage noGuestNoteImg =
        renderer.renderRow(new LabelData[] {noGuestNoNote, null}, geometry);
    BufferedImage noHeaderImg =
        renderer.renderRow(new LabelData[] {noHeaderNoGuestNoNote, null}, geometry);
    BufferedImage blankImg = renderer.renderRow(new LabelData[] {blankStrings, null}, geometry);

    assertNoBlackOutsideBoxes(noGuestNoteImg, geometry);
    assertNoBlackOutsideBoxes(noHeaderImg, geometry);

    int fullLastY = lastBlackYInRect(fullImg, 16, 0, 304, 240);
    int noNoteLastY = lastBlackYInRect(noGuestNoteImg, 16, 0, 304, 240);
    int noHeaderLastY = lastBlackYInRect(noHeaderImg, 16, 0, 304, 240);

    // Without note, bottom of ink moves significantly higher (note lines skipped).
    assertTrue(
        "Expected ink bottom without note (" + noNoteLastY + ") < full (" + fullLastY + ")",
        noNoteLastY + 35 < fullLastY);

    // Without guest, the right half of the unit band has no "a.n." pixels.
    int unitBandTop = noNoteLastY - 22;
    int fullRightMetaInk = countBlackInRect(fullImg, 16 + 150, unitBandTop, 154, 26);
    int noGuestRightMetaInk = countBlackInRect(noGuestNoteImg, 16 + 150, unitBandTop, 154, 26);
    assertTrue("Full label should have guest text on right", fullRightMetaInk > 80);
    assertEquals("Missing guest must not draw 'a.n.' on right", 0, noGuestRightMetaInk);

    // Without header, itemName + unit move up by header line height.
    assertTrue(
        "Expected ink bottom without header (" + noHeaderLastY + ") < with header ("
            + noNoteLastY + ")",
        noHeaderLastY + 20 < noNoteLastY);
    int noHeaderFirstY = firstBlackYInRect(noHeaderImg, 16, 0, 304, 240);
    assertTrue("Moved-up item should start near top margin", noHeaderFirstY < 25);

    // Whitespace-only optional fields behave identically to null.
    assertEquals(noHeaderLastY, lastBlackYInRect(blankImg, 16, 0, 304, 240));
    assertEquals(
        countBlackInRect(noHeaderImg, 16, 0, 304, 240),
        countBlackInRect(blankImg, 16, 0, 304, 240));
  }

  @Test
  public void writesPd2SamplePreviewPngs() throws IOException {
    Path outDir = Paths.get("target", "label-preview");
    List<Path> written = LabelPreviewDump.writeSamplePreviews(outDir);

    assertFalse(written.isEmpty());
    Path previewRow1 = outDir.resolve("preview-row1.png");
    Path previewRow2 = outDir.resolve("preview-row2.png");
    assertTrue(Files.isRegularFile(previewRow1));
    assertTrue(Files.isRegularFile(previewRow2));

    BufferedImage r1 = ImageIO.read(previewRow1.toFile());
    BufferedImage r2 = ImageIO.read(previewRow2.toFile());
    assertEquals(688, r1.getWidth());
    assertEquals(240, r1.getHeight());
    assertEquals(688, r2.getWidth());
    assertEquals(240, r2.getHeight());
  }

  private static boolean hasUnpairedSurrogate(String s) {
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (Character.isHighSurrogate(c)) {
        if (i + 1 >= s.length() || !Character.isLowSurrogate(s.charAt(i + 1))) {
          return true;
        }
        i++;
      } else if (Character.isLowSurrogate(c)) {
        return true;
      }
    }
    return false;
  }

  @Test
  public void ellipsizeAndWrapTextNeverSplitSurrogatePairs() {
    BufferedImage probe = new BufferedImage(10, 10, BufferedImage.TYPE_BYTE_BINARY);
    FontMetrics fm = metricsFor(probe, BundledFonts.regular().deriveFont(20f));

    String emoji = "\uD83D\uDE00"; // U+1F600 GRINNING FACE
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 30; i++) {
      sb.append(emoji);
    }
    String allEmojis = sb.toString();

    for (int width = 30; width <= 220; width += 7) {
      String ellipsized = LabelRenderer.ellipsize(allEmojis, fm, width);
      assertFalse(
          "ellipsize split surrogate pair at width=" + width + ": " + ellipsized,
          hasUnpairedSurrogate(ellipsized));
      assertTrue(fm.stringWidth(ellipsized) <= width);

      List<String> wrapped = LabelRenderer.wrapText(allEmojis, fm, width, 2);
      assertFalse(wrapped.isEmpty());
      for (String line : wrapped) {
        assertFalse(
            "wrapText split surrogate pair at width=" + width + ": " + line,
            hasUnpairedSurrogate(line));
      }
    }
  }
}
