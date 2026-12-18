package id.modefashion.printer.label;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Encodes 1-bit roll-row bitmaps into Argox PPLA wire bytes.
 *
 * <p>Wire framing matches the hardware-proven Argox OS-214NU spike
 * ({@code gen_spike_files.py}, module-A top-down 1-bit BMP, metric placement):
 * <ol>
 *   <li>{@code <STX>x<mod>G<name>\r\n} — delete existing stored graphic</li>
 *   <li>{@code <STX>I<mod>b<name>\r<62-byte BMP header + top-down 4-byte-padded raster>\r\n}
 *       — download 1-bit BMP into module RAM (positive {@code biHeight}, scanlines written
 *       top-to-bottom so OS-214NU prints upright)</li>
 *   <li>{@code <STX>L\r\nm\r\nD11\r\n1Y11000<row4><col4><name>\r\nE\r\n} — print one copy at
 *       metric (0.1 mm) row/column coordinates</li>
 * </ol>
 *
 * <p>Input images must be {@link BufferedImage#TYPE_BYTE_BINARY} with width a positive multiple
 * of 8. Pixel sample value {@code 0} in the image's own raster model represents black (encoded as
 * BMP palette index {@code 0} = RGB {@code 0x000000}); any non-zero pixel sample represents white
 * (BMP palette index {@code 1} = RGB {@code 0xFFFFFF}).
 *
 * <p>Pure in-memory encoder: performs no I/O and has no printer or transport dependencies.
 */
public final class PplaEncoder {
  public static final int DEFAULT_DPI = 203;
  public static final int DEFAULT_DOTS_PER_MM = 8;
  public static final char DEFAULT_IMAGE_MODULE = 'A';
  public static final int BMP_HEADER_SIZE = 62;
  public static final int BMP_PELS_PER_METER_203DPI = 7992;

  private static final byte STX = 0x02;
  private static final String CRLF = "\r\n";
  private static final int MAX_METRIC_COORD = 9999;
  private static final Pattern IMAGE_NAME_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,16}");

  private final char imageModule;
  private final int dpi;
  private final int dotsPerMm;
  private final int pelsPerMeter;

  /** Creates an encoder with the proven Argox OS-214NU defaults (module A, 203 dpi). */
  public PplaEncoder() {
    this(DEFAULT_IMAGE_MODULE, DEFAULT_DPI);
  }

  /**
   * Creates an encoder for the given PPLA memory module and printhead DPI.
   *
   * @param imageModule PPLA memory module letter ({@code 'A'}..{@code 'Z'}, typically {@code 'A'})
   * @param dpi printhead resolution in dots per inch (typically {@code 203})
   */
  public PplaEncoder(char imageModule, int dpi) {
    if (imageModule < 'A' || imageModule > 'Z') {
      throw new IllegalArgumentException(
          "PPLA image module must be an uppercase ASCII letter A..Z, got: " + imageModule);
    }
    if (dpi <= 0) {
      throw new IllegalArgumentException("DPI must be positive, got: " + dpi);
    }
    int resolvedDotsPerMm = (dpi == DEFAULT_DPI)
        ? DEFAULT_DOTS_PER_MM
        : (int) Math.rint(dpi / 25.4);
    if (resolvedDotsPerMm <= 0) {
      throw new IllegalArgumentException("DPI too small to represent dots/mm: " + dpi);
    }
    this.imageModule = imageModule;
    this.dpi = dpi;
    this.dotsPerMm = resolvedDotsPerMm;
    this.pelsPerMeter = (dpi == DEFAULT_DPI)
        ? BMP_PELS_PER_METER_203DPI
        : (int) Math.rint(dpi / 0.0254);
  }

  public char getImageModule() {
    return imageModule;
  }

  public int getDpi() {
    return dpi;
  }

  public int getDotsPerMm() {
    return dotsPerMm;
  }

  /**
   * Converts a dot offset to PPLA metric coordinate units (0.1 mm, range {@code 0..9999}) at the
   * default 203 dpi (8 dots/mm), matching {@code dots_to_ppla_metric()} in the hardware spike.
   */
  public static int dotsToMetric(int dots) {
    return dotsToMetric(dots, DEFAULT_DOTS_PER_MM);
  }

  /**
   * Converts a dot offset to PPLA metric coordinate units (0.1 mm, range {@code 0..9999}).
   *
   * <p>Uses IEEE-754 round-half-to-even ({@link Math#rint(double)}) on
   * {@code (dots * 10.0) / dotsPerMm} to match Python 3's {@code round(dots * 10 / dots_per_mm)}
   * in {@code gen_spike_files.py}.
   */
  public static int dotsToMetric(int dots, int dotsPerMm) {
    if (dots < 0) {
      throw new IllegalArgumentException("PPLA coordinate offset must be >= 0 dots, got: " + dots);
    }
    if (dotsPerMm <= 0) {
      throw new IllegalArgumentException("dotsPerMm must be positive, got: " + dotsPerMm);
    }
    long tenthMm = (long) Math.rint((dots * 10.0) / dotsPerMm);
    if (tenthMm < 0 || tenthMm > MAX_METRIC_COORD) {
      throw new IllegalArgumentException(
          "PPLA metric coordinate " + tenthMm + " out of 4-digit range 0.." + MAX_METRIC_COORD);
    }
    return (int) tenthMm;
  }

  /**
   * Converts a millimetre offset (such as {@code label.<id>.lift.mm}) directly to PPLA metric
   * units (0.1 mm, range {@code 0..9999}).
   */
  public static int mmToMetric(double mm) {
    if (Double.isNaN(mm) || Double.isInfinite(mm) || mm < 0.0) {
      throw new IllegalArgumentException("Offset in mm must be finite and >= 0, got: " + mm);
    }
    long tenthMm = (long) Math.rint(mm * 10.0);
    if (tenthMm < 0 || tenthMm > MAX_METRIC_COORD) {
      throw new IllegalArgumentException(
          "PPLA metric coordinate " + tenthMm + " out of 4-digit range 0.." + MAX_METRIC_COORD);
    }
    return (int) tenthMm;
  }

  /**
   * Encodes one roll-row image at {@code col = 0} and the given vertical lift in dots.
   *
   * @param imageName PPLA stored graphic name (1–16 ASCII chars {@code [A-Za-z0-9_-]})
   * @param row1bit 1-bit image ({@link BufferedImage#TYPE_BYTE_BINARY}, width multiple of 8;
   *     pixel sample 0 = black, non-zero = white)
   * @param liftDots vertical placement offset in dots (>= 0), converted via {@link #dotsToMetric}
   * @return raw PPLA bytes for one roll row
   */
  public byte[] encodeRow(String imageName, BufferedImage row1bit, int liftDots) {
    return encodeRow(imageName, row1bit, liftDots, 0);
  }

  /**
   * Encodes one roll-row image at the given vertical lift and column offset in dots.
   *
   * @param imageName PPLA stored graphic name (1–16 ASCII chars {@code [A-Za-z0-9_-]})
   * @param row1bit 1-bit image ({@link BufferedImage#TYPE_BYTE_BINARY}, width multiple of 8;
   *     pixel sample 0 = black, non-zero = white)
   * @param liftDots vertical placement offset in dots (>= 0)
   * @param colOffsetDots horizontal placement offset in dots (>= 0)
   * @return raw PPLA bytes for one roll row
   */
  public byte[] encodeRow(
      String imageName, BufferedImage row1bit, int liftDots, int colOffsetDots) {
    int rowMetric = dotsToMetric(liftDots, dotsPerMm);
    int colMetric = dotsToMetric(colOffsetDots, dotsPerMm);
    return encodeRowMetric(imageName, row1bit, rowMetric, colMetric);
  }

  /**
   * Encodes one roll-row image using precomputed PPLA metric coordinates (0.1 mm units).
   *
   * @param imageName PPLA stored graphic name (1–16 ASCII chars {@code [A-Za-z0-9_-]})
   * @param row1bit 1-bit image ({@link BufferedImage#TYPE_BYTE_BINARY}, width multiple of 8;
   *     pixel sample 0 = black, non-zero = white)
   * @param rowOffsetTenthMm vertical row coordinate in 0.1 mm ({@code 0..9999})
   * @param colOffsetTenthMm horizontal column coordinate in 0.1 mm ({@code 0..9999})
   * @return raw PPLA bytes for one roll row
   */
  public byte[] encodeRowMetric(
      String imageName, BufferedImage row1bit, int rowOffsetTenthMm, int colOffsetTenthMm) {
    validateImageName(imageName);
    validateImage(row1bit);
    validateMetricCoord("row", rowOffsetTenthMm);
    validateMetricCoord("col", colOffsetTenthMm);

    int stride = bmpStride(row1bit.getWidth());
    int bmpSize = BMP_HEADER_SIZE + stride * row1bit.getHeight();
    ByteArrayOutputStream out = new ByteArrayOutputStream(bmpSize + 80);

    // 1. Delete existing stored image in module before downloading.
    out.write(STX);
    writeAscii(out, "x" + imageModule + "G" + imageName + CRLF);

    // 2. Download 1-bit BMP: bare CR terminates the name immediately before 'BM',
    //    and CRLF terminates the command after the fixed-length BMP payload.
    out.write(STX);
    writeAscii(out, "I" + imageModule + "b" + imageName + "\r");
    writeBmpTopDown(out, row1bit);
    writeAscii(out, CRLF);

    // 3. Label format: metric mode ('m'), 1x1 dot pitch ('D11'), 1Y placement, print ('E').
    out.write(STX);
    writeAscii(out, "L" + CRLF);
    writeAscii(out, "m" + CRLF);
    writeAscii(out, "D11" + CRLF);
    writeAscii(
        out,
        String.format(
            Locale.ROOT,
            "1Y11000%04d%04d%s%s",
            rowOffsetTenthMm,
            colOffsetTenthMm,
            imageName,
            CRLF));
    writeAscii(out, "E" + CRLF);

    return out.toByteArray();
  }

  /**
   * Encodes a 1-bit image as an uncompressed 1-bit Windows BMP with positive {@code biHeight},
   * explicit palette (index 0 = black, index 1 = white), 4-byte-aligned scanlines, and top-down
   * wire row order (row {@code y = 0} written first).
   */
  public byte[] encodeBmpTopDown(BufferedImage row1bit) {
    validateImage(row1bit);
    int stride = bmpStride(row1bit.getWidth());
    ByteArrayOutputStream out =
        new ByteArrayOutputStream(BMP_HEADER_SIZE + stride * row1bit.getHeight());
    writeBmpTopDown(out, row1bit);
    return out.toByteArray();
  }

  private void writeBmpTopDown(ByteArrayOutputStream out, BufferedImage row1bit) {
    int width = row1bit.getWidth();
    int height = row1bit.getHeight();
    int bytesPerRow = width >>> 3;
    int stride = bmpStride(width);
    int rasterSize = stride * height;
    int totalSize = BMP_HEADER_SIZE + rasterSize;

    ByteBuffer header = ByteBuffer.allocate(BMP_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN);
    // BITMAPFILEHEADER (14 bytes)
    header.put((byte) 'B');
    header.put((byte) 'M');
    header.putInt(totalSize);
    header.putShort((short) 0);
    header.putShort((short) 0);
    header.putInt(BMP_HEADER_SIZE);

    // BITMAPINFOHEADER (40 bytes)
    header.putInt(40);
    header.putInt(width);
    header.putInt(height); // always positive; wire rows are top-down for Argox OS-214NU <STX>IAb
    header.putShort((short) 1); // biPlanes
    header.putShort((short) 1); // biBitCount
    header.putInt(0); // biCompression (BI_RGB)
    header.putInt(rasterSize);
    header.putInt(pelsPerMeter);
    header.putInt(pelsPerMeter);
    header.putInt(2); // biClrUsed
    header.putInt(2); // biClrImportant

    // Explicit 2-entry RGBQUAD palette (8 bytes): index 0 = black, index 1 = white.
    header.put((byte) 0x00).put((byte) 0x00).put((byte) 0x00).put((byte) 0x00);
    header.put((byte) 0xFF).put((byte) 0xFF).put((byte) 0xFF).put((byte) 0x00);

    out.write(header.array(), 0, BMP_HEADER_SIZE);

    WritableRaster raster = row1bit.getRaster();
    int[] rowSamples = new int[width];
    byte[] scanline = new byte[stride];

    // Write scanlines top-to-bottom (y = 0 first, y = height - 1 last).
    // Trailing padding bytes scanline[bytesPerRow .. stride - 1] remain 0x00.
    for (int y = 0; y < height; y++) {
      raster.getSamples(0, y, width, 1, 0, rowSamples);
      for (int bx = 0; bx < bytesPerRow; bx++) {
        int packed = 0;
        int baseX = bx << 3;
        for (int bitPos = 0; bitPos < 8; bitPos++) {
          // Sample 0 = black -> bit 0; non-zero = white -> bit 1. MSB = leftmost dot.
          if (rowSamples[baseX + bitPos] != 0) {
            packed |= (1 << (7 - bitPos));
          }
        }
        scanline[bx] = (byte) packed;
      }
      out.write(scanline, 0, stride);
    }
  }

  private static int bmpStride(int width) {
    int bytesPerRow = width >>> 3;
    return (bytesPerRow + 3) & ~3;
  }

  private static void writeAscii(ByteArrayOutputStream out, String text) {
    byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
    out.write(bytes, 0, bytes.length);
  }

  private static void validateImageName(String imageName) {
    if (imageName == null || !IMAGE_NAME_PATTERN.matcher(imageName).matches()) {
      throw new IllegalArgumentException(
          "PPLA image name must match [A-Za-z0-9_-]{1,16}, got: " + imageName);
    }
  }

  private static void validateImage(BufferedImage row1bit) {
    if (row1bit == null) {
      throw new IllegalArgumentException("row1bit image must not be null");
    }
    if (row1bit.getType() != BufferedImage.TYPE_BYTE_BINARY) {
      throw new IllegalArgumentException(
          "Expected BufferedImage.TYPE_BYTE_BINARY ("
              + BufferedImage.TYPE_BYTE_BINARY
              + "), got type: "
              + row1bit.getType());
    }
    int width = row1bit.getWidth();
    int height = row1bit.getHeight();
    if (width <= 0 || (width & 7) != 0) {
      throw new IllegalArgumentException(
          "BMP width must be a positive multiple of 8, got: " + width);
    }
    if (height <= 0) {
      throw new IllegalArgumentException("BMP height must be positive, got: " + height);
    }
  }

  private static void validateMetricCoord(String label, int value) {
    if (value < 0 || value > MAX_METRIC_COORD) {
      throw new IllegalArgumentException(
          "PPLA "
              + label
              + " metric coordinate must be in 0.."
              + MAX_METRIC_COORD
              + ", got: "
              + value);
    }
  }
}
