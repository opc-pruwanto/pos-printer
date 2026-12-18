package id.modefashion.printer.label;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Test-only helper that renders the 3-label PD2 sample and writes PNG rows to
 * {@code target/label-preview/} for visual comparison against the hardware spike's
 * {@code preview/preview-pd2-row*.png}.
 */
public final class LabelPreviewDump {
  private static final int BLACK_RGB = 0xFF000000;
  private static final int WHITE_RGB = 0xFFFFFFFF;
  private static final int BOX_OUTLINE_GRAY_RGB = 0xFFA0A0A0;

  private LabelPreviewDump() {}

  /** Returns the 3-label sample matching {@code gen_spike_files.py}'s PD2 sample texts. */
  public static List<LabelData> pd2SampleLabels() {
    return Arrays.asList(
        pd2SampleLabel("1/3"),
        pd2SampleLabel("2/3"),
        pd2SampleLabel("3/3"));
  }

  public static LabelData pd2SampleLabel(String unit) {
    return new LabelData(
        "BAR",
        "17 Dec 2026 19:04",
        "Meja 12",
        "ES KOPI SUSU GULA AREN (LARGE)",
        unit,
        "Budi",
        "less ice, no sugar, pisah gula aren ya kak");
  }

  /**
   * Renders the v2 layout review previews (full 2-sticker rows with grey sticker-box outlines)
   * into {@code outputDir}:
   * <ul>
   *   <li>{@code v2-example.png}: user's BAR example next to a 2/3 KITCHEN sticker</li>
   *   <li>{@code v2-worst-case.png}: long wrapping item, long note, long guest, long table</li>
   *   <li>{@code v2-minimal.png}: no table / no guest / no note</li>
   * </ul>
   */
  public static List<Path> writeV2Previews(Path outputDir) throws IOException {
    Files.createDirectories(outputDir);
    LabelGeometry geometry = LabelGeometry.defaults();
    LabelRenderer renderer = new LabelRenderer();
    List<Path> written = new ArrayList<Path>();

    LabelData[] exampleRow =
        new LabelData[] {
          new LabelData(
              "BAR",
              "17 Dec 2026 19:04",
              "Meja A",
              "Es Teh Manis",
              "1/1",
              "Dian",
              "Gula sedikit"),
          new LabelData(
              "KITCHEN",
              "17 Dec 2026 19:04",
              "Meja 12",
              "Nasi Goreng Spesial",
              "2/3",
              "Budi",
              "Pedas tanpa bawang")
        };
    written.add(writeOutlinedRow(renderer, geometry, exampleRow, outputDir.resolve("v2-example.png")));

    LabelData[] worstCaseRow =
        new LabelData[] {
          new LabelData(
              "KITCHEN",
              "31 Dec 2026 23:59",
              "Meja VIP Teras Lantai 2",
              "ES KOPI SUSU GULA AREN SPECIAL EXTRA CREAMY LARGE",
              "10/40",
              "Alexander Bartholomew",
              "less ice, no sugar, pisah gula aren ya kak, tolong sedotan dua dan tisu"),
          new LabelData(
              "BARISTA LOUNGE",
              "28 May 2026 23:59",
              "Meja Outdoor Balcony Corner 99",
              "AYAM BAKAR MADU SAMBAL MATAH KOMPLIT PAKET JUMBO",
              "2/3",
              "Siti Rahmawati Putri",
              "sambal pisah, nasi setengah, tanpa timun, tambah kerupuk dan sendok garpu")
        };
    written.add(
        writeOutlinedRow(renderer, geometry, worstCaseRow, outputDir.resolve("v2-worst-case.png")));

    LabelData[] minimalRow =
        new LabelData[] {
          new LabelData("BAR", "5 Jan 2027 00:07", null, "Es Teh Manis", "1/1", null, null),
          new LabelData(
              "KITCHEN", "5 Jan 2027 00:07", null, "Nasi Goreng Spesial", "2/2", null, null)
        };
    written.add(writeOutlinedRow(renderer, geometry, minimalRow, outputDir.resolve("v2-minimal.png")));

    return written;
  }

  private static Path writeOutlinedRow(
      LabelRenderer renderer, LabelGeometry geometry, LabelData[] row, Path path)
      throws IOException {
    BufferedImage binaryRow = renderer.renderRow(row, geometry);
    BufferedImage outlined = withGreyBoxOutlines(binaryRow, geometry);
    ImageIO.write(outlined, "PNG", path.toFile());
    return path;
  }

  /**
   * Renders the 3-label PD2 sample and writes both raw 1-bit row PNGs ({@code row1.png},
   * {@code row2.png}) and grey-box-outlined preview PNGs ({@code preview-row1.png},
   * {@code preview-row2.png}) into {@code outputDir}.
   */
  public static List<Path> writeSamplePreviews(Path outputDir) throws IOException {
    Files.createDirectories(outputDir);
    LabelGeometry geometry = LabelGeometry.defaults();
    LabelRenderer renderer = new LabelRenderer();
    List<LabelData[]> rows = LabelLayout.rows(pd2SampleLabels(), geometry.getColumnCount());

    List<Path> written = new ArrayList<Path>();
    for (int i = 0; i < rows.size(); i++) {
      int rowNum = i + 1;
      BufferedImage binaryRow = renderer.renderRow(rows.get(i), geometry);

      Path rawPath = outputDir.resolve("row" + rowNum + ".png");
      ImageIO.write(binaryRow, "PNG", rawPath.toFile());
      written.add(rawPath);

      BufferedImage outlined = withGreyBoxOutlines(binaryRow, geometry);
      Path previewPath = outputDir.resolve("preview-row" + rowNum + ".png");
      ImageIO.write(outlined, "PNG", previewPath.toFile());
      written.add(previewPath);
    }
    return written;
  }

  /**
   * Converts a 1-bit row bitmap to 8-bit grayscale and draws 1-px grey sticker-box outlines on
   * white pixels only (matching {@code save_preview_with_boxes} in {@code gen_spike_files.py}).
   */
  private static BufferedImage withGreyBoxOutlines(BufferedImage binaryRow, LabelGeometry g) {
    int w = binaryRow.getWidth();
    int h = binaryRow.getHeight();
    BufferedImage gray = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        boolean isBlack = binaryRow.getRaster().getSample(x, y, 0) == 0;
        gray.setRGB(x, y, isBlack ? BLACK_RGB : WHITE_RGB);
      }
    }

    int[] colX = g.getColXDots();
    int boxW = g.getBoxWDots();
    int boxH = g.getBoxHDots();
    for (int cx : colX) {
      int x0 = cx;
      int x1 = cx + boxW - 1;
      int y0 = 0;
      int y1 = boxH - 1;
      for (int x = Math.max(0, x0); x <= Math.min(w - 1, x1); x++) {
        outlineIfWhite(gray, x, y0);
        outlineIfWhite(gray, x, y1);
      }
      for (int y = Math.max(0, y0); y <= Math.min(h - 1, y1); y++) {
        outlineIfWhite(gray, x0, y);
        outlineIfWhite(gray, x1, y);
      }
    }
    return gray;
  }

  private static void outlineIfWhite(BufferedImage gray, int x, int y) {
    if (gray.getRGB(x, y) == WHITE_RGB) {
      gray.setRGB(x, y, BOX_OUTLINE_GRAY_RGB);
    }
  }

  public static void main(String[] args) throws IOException {
    if (args.length > 0 && "--v2".equals(args[0])) {
      Path outDir =
          args.length > 1 ? Paths.get(args[1]) : Paths.get("target", "label-preview-v2");
      List<Path> files = writeV2Previews(outDir);
      for (Path p : files) {
        System.out.println(p.toAbsolutePath());
      }
      return;
    }
    Path outDir =
        args.length > 0 ? Paths.get(args[0]) : Paths.get("target", "label-preview");
    List<Path> files = writeSamplePreviews(outDir);
    for (Path p : files) {
      System.out.println(p.toAbsolutePath());
    }
  }
}
