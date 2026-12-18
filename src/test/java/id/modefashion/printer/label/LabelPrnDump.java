package id.modefashion.printer.label;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import javax.imageio.ImageIO;

/**
 * Test-scope CLI harness that generates {@code calibrate.prn}, {@code sample-3labels.prn}, and
 * matching PNG previews under {@code target/label-prn/} using the hardware-proven default profile.
 */
public final class LabelPrnDump {
  private static final int BLACK_RGB = 0xFF000000;
  private static final int WHITE_RGB = 0xFFFFFFFF;
  private static final int BOX_OUTLINE_GRAY_RGB = 0xFFA0A0A0;
  private static final int BOX_HALO_GRAY_RGB = 0xFFB9B9B9;

  private static final String DEFAULT_PROFILE_PROPS =
      "label.printers = argox1\n" + "label.argox1.queue = ARGOX_RAW\n";

  private LabelPrnDump() {}

  public static void main(String[] args) throws IOException {
    Path outDir = args.length > 0 ? Paths.get(args[0]) : Paths.get("target", "label-prn");
    dump(outDir);
  }

  public static void dump(Path outDir) throws IOException {
    Files.createDirectories(outDir);

    Properties props = new Properties();
    props.load(new StringReader(DEFAULT_PROFILE_PROPS));
    LabelPrinterProfile.LoadResult loaded = LabelPrinterProfile.load(props);
    LabelPrinterProfile profile = loaded.profile("argox1");
    if (profile == null) {
      throw new IllegalStateException("Failed to load default argox1 profile: " + loaded);
    }

    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    LabelGeometry geometry = profile.geometry();

    // 1. Calibration row (.prn + preview PNG).
    BufferedImage calibImg = rowPrinter.renderCalibrationRow();
    byte[] calibPrn = rowPrinter.calibrationBytes();
    Path calibPrnPath = outDir.resolve("calibrate.prn");
    Files.write(calibPrnPath, calibPrn);

    Path calibPreviewPath = outDir.resolve("preview-calibrate.png");
    ImageIO.write(withGreyBoxOutlines(calibImg, geometry, true), "PNG", calibPreviewPath.toFile());

    // 2. 3-label sample (.prn + preview PNGs per row).
    List<LabelData> sampleLabels = LabelPreviewDump.pd2SampleLabels();
    List<BufferedImage> sampleRows = rowPrinter.renderLabelRows(sampleLabels);
    byte[] samplePrn = rowPrinter.encodeLabelRows(sampleRows);
    Path samplePrnPath = outDir.resolve("sample-3labels.prn");
    Files.write(samplePrnPath, samplePrn);

    System.out.printf(
        Locale.ROOT,
        "PRN  %-48s  size=%d  sha256=%s%n",
        calibPrnPath.toAbsolutePath(),
        calibPrn.length,
        sha256Hex(calibPrn));
    System.out.printf(
        Locale.ROOT,
        "PRN  %-48s  size=%d  sha256=%s%n",
        samplePrnPath.toAbsolutePath(),
        samplePrn.length,
        sha256Hex(samplePrn));
    System.out.printf(Locale.ROOT, "PNG  %s%n", calibPreviewPath.toAbsolutePath());

    for (int i = 0; i < sampleRows.size(); i++) {
      Path rowPreviewPath = outDir.resolve("preview-sample-row" + (i + 1) + ".png");
      ImageIO.write(
          withGreyBoxOutlines(sampleRows.get(i), geometry, false),
          "PNG",
          rowPreviewPath.toFile());
      System.out.printf(Locale.ROOT, "PNG  %s%n", rowPreviewPath.toAbsolutePath());
    }
  }

  private static BufferedImage withGreyBoxOutlines(
      BufferedImage binaryRow, LabelGeometry g, boolean highlightHalo) {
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
    int yOffset = Math.max(0, h - boxH);
    for (int cx : colX) {
      int x0 = cx;
      int x1 = cx + boxW - 1;
      int y0 = yOffset;
      int y1 = yOffset + boxH - 1;
      outlineRectOnWhite(gray, x0, y0, x1, y1, BOX_OUTLINE_GRAY_RGB);
      if (highlightHalo) {
        outlineRectOnWhite(gray, x0 - 1, y0 - 1, x1 + 1, y1 + 1, BOX_HALO_GRAY_RGB);
        outlineRectOnWhite(gray, x0 + 1, y0 + 1, x1 - 1, y1 - 1, BOX_HALO_GRAY_RGB);
      }
    }
    return gray;
  }

  private static void outlineRectOnWhite(
      BufferedImage gray, int x0, int y0, int x1, int y1, int rgb) {
    int w = gray.getWidth();
    int h = gray.getHeight();
    for (int x = Math.max(0, x0); x <= Math.min(w - 1, x1); x++) {
      if (y0 >= 0 && y0 < h && gray.getRGB(x, y0) == WHITE_RGB) {
        gray.setRGB(x, y0, rgb);
      }
      if (y1 >= 0 && y1 < h && gray.getRGB(x, y1) == WHITE_RGB) {
        gray.setRGB(x, y1, rgb);
      }
    }
    for (int y = Math.max(0, y0); y <= Math.min(h - 1, y1); y++) {
      if (x0 >= 0 && x0 < w && gray.getRGB(x0, y) == WHITE_RGB) {
        gray.setRGB(x0, y, rgb);
      }
      if (x1 >= 0 && x1 < w && gray.getRGB(x1, y) == WHITE_RGB) {
        gray.setRGB(x1, y, rgb);
      }
    }
  }

  private static String sha256Hex(byte[] bytes) {
    try {
      MessageDigest md = MessageDigest.getInstance("SHA-256");
      byte[] digest = md.digest(bytes);
      StringBuilder sb = new StringBuilder(digest.length * 2);
      for (byte b : digest) {
        sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
      }
      return sb.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
