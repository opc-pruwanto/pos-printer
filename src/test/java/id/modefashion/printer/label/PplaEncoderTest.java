package id.modefashion.printer.label;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public class PplaEncoderTest {

  private static final int SYNTH_WIDTH = 688;
  private static final int SYNTH_HEIGHT = 240;
  private static final String SYNTH_NAME = "L1";
  private static final int SYNTH_LIFT_DOTS = 12; // 1.5 mm at 8 dots/mm -> 0015

  /** Same deterministic pixel formula as src/test/resources/label/make_ppla_fixture.py. */
  private static boolean isSyntheticBlack(int x, int y) {
    if (x < 2 || x >= SYNTH_WIDTH - 2 || y < 2 || y >= SYNTH_HEIGHT - 2) {
      return true;
    }
    if (x == y) {
      return true;
    }
    if (y >= 6 && y < 14 && x >= 10 && x < 90) {
      return true;
    }
    if (y == 4 && (x % 9 == 0)) {
      return true;
    }
    if (x >= 16 && x < SYNTH_WIDTH - 16 && y >= 16 && y < SYNTH_HEIGHT - 16) {
      return ((x / 8) + (y / 8)) % 2 == 0;
    }
    return false;
  }

  private static BufferedImage buildSyntheticImageByRaster() {
    BufferedImage img =
        new BufferedImage(SYNTH_WIDTH, SYNTH_HEIGHT, BufferedImage.TYPE_BYTE_BINARY);
    WritableRaster raster = img.getRaster();
    for (int y = 0; y < SYNTH_HEIGHT; y++) {
      for (int x = 0; x < SYNTH_WIDTH; x++) {
        // Pixel sample 0 = black, 1 = white.
        raster.setSample(x, y, 0, isSyntheticBlack(x, y) ? 0 : 1);
      }
    }
    return img;
  }

  private static byte[] readResourceBytes(String path) throws IOException {
    InputStream in = PplaEncoderTest.class.getResourceAsStream(path);
    assertNotNull("Missing test resource: " + path, in);
    try {
      ByteArrayOutputStream buf = new ByteArrayOutputStream();
      byte[] chunk = new byte[4096];
      int n;
      while ((n = in.read(chunk)) != -1) {
        buf.write(chunk, 0, n);
      }
      return buf.toByteArray();
    } finally {
      in.close();
    }
  }

  private static void assertBytesEqualWithOffset(byte[] expected, byte[] actual) {
    int minLen = Math.min(expected.length, actual.length);
    for (int i = 0; i < minLen; i++) {
      if (expected[i] != actual[i]) {
        fail(
            String.format(
                "Byte mismatch at offset %d (0x%X): expected 0x%02X, actual 0x%02X "
                    + "(expected len=%d, actual len=%d)",
                i, i, expected[i] & 0xFF, actual[i] & 0xFF, expected.length, actual.length));
      }
    }
    if (expected.length != actual.length) {
      fail(
          String.format(
              "Length mismatch at offset %d: expected %d bytes, actual %d bytes",
              minLen, expected.length, actual.length));
    }
  }

  @Test
  public void encodeRowMatchesGoldenSpikeFixtureByteForByte() throws IOException {
    byte[] expected = readResourceBytes("/label/ppla-row-synthetic.bin");
    BufferedImage synthetic = buildSyntheticImageByRaster();

    PplaEncoder encoder = new PplaEncoder();
    byte[] actual = encoder.encodeRow(SYNTH_NAME, synthetic, SYNTH_LIFT_DOTS);

    assertBytesEqualWithOffset(expected, actual);
  }

  @Test
  public void graphics2dBlackAndWhiteMatchSampleZeroBlackConvention() {
    BufferedImage viaGraphics = new BufferedImage(16, 4, BufferedImage.TYPE_BYTE_BINARY);
    Graphics2D g = viaGraphics.createGraphics();
    try {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, 16, 4);
      g.setColor(Color.BLACK);
      g.fillRect(0, 0, 8, 1); // row 0, left 8 pixels black
    } finally {
      g.dispose();
    }

    BufferedImage viaRaster = new BufferedImage(16, 4, BufferedImage.TYPE_BYTE_BINARY);
    WritableRaster r = viaRaster.getRaster();
    for (int y = 0; y < 4; y++) {
      for (int x = 0; x < 16; x++) {
        r.setSample(x, y, 0, (y == 0 && x < 8) ? 0 : 1);
      }
    }

    PplaEncoder encoder = new PplaEncoder();
    assertArrayEquals(
        encoder.encodeRow("G2D", viaRaster, 0), encoder.encodeRow("G2D", viaGraphics, 0));
  }

  @Test
  public void bmpRowsAreWrittenTopDownWithPositiveHeightAndFourBytePadding() {
    // 16x4 image: 2 data bytes per row -> padded to 4-byte stride (2 trailing 0x00 bytes).
    // Row 0: x=0..7 black (0x00), x=8..15 white (0xFF)
    // Row 1: alternating black/white pixels (0x55), then white (0xFF)
    // Row 2: all white (0xFF, 0xFF)
    // Row 3: x=0..7 white (0xFF), x=8..15 black (0x00)
    BufferedImage img = new BufferedImage(16, 4, BufferedImage.TYPE_BYTE_BINARY);
    WritableRaster r = img.getRaster();
    for (int y = 0; y < 4; y++) {
      for (int x = 0; x < 16; x++) {
        r.setSample(x, y, 0, 1); // white
      }
    }
    for (int x = 0; x < 8; x++) {
      r.setSample(x, 0, 0, 0); // row 0 left half black
    }
    for (int x = 0; x < 8; x += 2) {
      r.setSample(x, 1, 0, 0); // row 1 even pixels black -> 0b01010101 = 0x55
    }
    for (int x = 8; x < 16; x++) {
      r.setSample(x, 3, 0, 0); // row 3 right half black
    }

    PplaEncoder encoder = new PplaEncoder();
    byte[] bmp = encoder.encodeBmpTopDown(img);

    // 62-byte header + 4 rows * 4-byte stride = 78 bytes.
    assertEquals(78, bmp.length);
    assertEquals((byte) 'B', bmp[0]);
    assertEquals((byte) 'M', bmp[1]);

    ByteBuffer hdr = ByteBuffer.wrap(bmp, 0, PplaEncoder.BMP_HEADER_SIZE)
        .order(ByteOrder.LITTLE_ENDIAN);
    assertEquals(78, hdr.getInt(2)); // bfSize
    assertEquals(62, hdr.getInt(10)); // bfOffBits
    assertEquals(40, hdr.getInt(14)); // biSize
    assertEquals(16, hdr.getInt(18)); // biWidth
    assertEquals(4, hdr.getInt(22)); // biHeight must be POSITIVE (+4)
    assertEquals(1, hdr.getShort(26)); // biPlanes
    assertEquals(1, hdr.getShort(28)); // biBitCount
    assertEquals(0, hdr.getInt(30)); // biCompression
    assertEquals(16, hdr.getInt(34)); // biSizeImage (4 rows * 4 stride)
    assertEquals(7992, hdr.getInt(38)); // biXPelsPerMeter
    assertEquals(7992, hdr.getInt(42)); // biYPelsPerMeter
    assertEquals(2, hdr.getInt(46)); // biClrUsed
    assertEquals(2, hdr.getInt(50)); // biClrImportant

    // Palette: index 0 = black (00 00 00 00), index 1 = white (FF FF FF 00).
    byte[] expectedPalette = new byte[] {0x00, 0x00, 0x00, 0x00, (byte) 0xFF, (byte) 0xFF, (byte) 0xFF, 0x00};
    byte[] actualPalette = new byte[8];
    System.arraycopy(bmp, 54, actualPalette, 0, 8);
    assertArrayEquals(expectedPalette, actualPalette);

    // First raster row in payload MUST be image row 0 (top-down), last MUST be image row 3.
    byte[] expectedRaster =
        new byte[] {
          0x00, (byte) 0xFF, 0x00, 0x00, // row 0 + 2 pad bytes
          0x55, (byte) 0xFF, 0x00, 0x00, // row 1 + 2 pad bytes
          (byte) 0xFF, (byte) 0xFF, 0x00, 0x00, // row 2 + 2 pad bytes
          (byte) 0xFF, 0x00, 0x00, 0x00 // row 3 + 2 pad bytes
        };
    byte[] actualRaster = new byte[16];
    System.arraycopy(bmp, PplaEncoder.BMP_HEADER_SIZE, actualRaster, 0, 16);
    assertArrayEquals(expectedRaster, actualRaster);
  }

  @Test
  public void dotsToMetricMatchesSpikeValuesAndRounding() {
    // Spec / task required cases at 203 dpi (8 dots/mm):
    assertEquals(0, PplaEncoder.dotsToMetric(0));
    assertEquals(15, PplaEncoder.dotsToMetric(12)); // 1.5 mm lift -> 0015
    assertEquals(20, PplaEncoder.dotsToMetric(16)); // 2.0 mm -> 0020
    assertEquals(460, PplaEncoder.dotsToMetric(368)); // 46.0 mm -> 0460

    // Direct 1.5 mm conversion:
    assertEquals(15, PplaEncoder.mmToMetric(1.5));

    // Additional batch 3 spike values:
    assertEquals(10, PplaEncoder.dotsToMetric(8)); // 1.0 mm -> 0010
    assertEquals(30, PplaEncoder.dotsToMetric(24)); // 3.0 mm -> 0030

    // Python 3 round-half-to-even parity (dots * 10 / 8):
    assertEquals(1, PplaEncoder.dotsToMetric(1)); // 1.25 -> 1
    assertEquals(2, PplaEncoder.dotsToMetric(2)); // 2.5 -> 2 (even)
    assertEquals(4, PplaEncoder.dotsToMetric(3)); // 3.75 -> 4
    assertEquals(5, PplaEncoder.dotsToMetric(4)); // 5.0 -> 5
    assertEquals(8, PplaEncoder.dotsToMetric(6)); // 7.5 -> 8 (even)
    assertEquals(12, PplaEncoder.dotsToMetric(10)); // 12.5 -> 12 (even)
  }

  @Test
  public void encodeRowUsesConfiguredModuleAndColumnOffset() {
    BufferedImage img = new BufferedImage(8, 2, BufferedImage.TYPE_BYTE_BINARY);
    PplaEncoder encoder = new PplaEncoder('D', 203);

    byte[] out = encoder.encodeRow("ROW2", img, 12, 16);
    String expectedHead = "\u0002xDGROW2\r\n\u0002IDbROW2\rBM";
    String expectedTail = "\r\n\u0002L\r\nm\r\nD11\r\n1Y1100000150020ROW2\r\nE\r\n";
    String head = new String(out, 0, expectedHead.length(), StandardCharsets.US_ASCII);
    String tail =
        new String(
            out,
            out.length - expectedTail.length(),
            expectedTail.length(),
            StandardCharsets.US_ASCII);

    assertEquals(expectedHead, head);
    assertEquals(expectedTail, tail);
  }

  @Test(expected = IllegalArgumentException.class)
  public void dotsToMetricRejectsNegativeDots() {
    PplaEncoder.dotsToMetric(-1);
  }

  @Test(expected = IllegalArgumentException.class)
  public void dotsToMetricRejectsOverflowPastFourDigits() {
    PplaEncoder.dotsToMetric(8000); // 10000 > 9999
  }

  @Test(expected = IllegalArgumentException.class)
  public void encodeRowRejectsNonBinaryImage() {
    BufferedImage rgb = new BufferedImage(16, 4, BufferedImage.TYPE_INT_RGB);
    new PplaEncoder().encodeRow("L1", rgb, 0);
  }

  @Test(expected = IllegalArgumentException.class)
  public void encodeRowRejectsWidthNotMultipleOfEight() {
    BufferedImage badWidth = new BufferedImage(10, 4, BufferedImage.TYPE_BYTE_BINARY);
    new PplaEncoder().encodeRow("L1", badWidth, 0);
  }

  @Test(expected = IllegalArgumentException.class)
  public void encodeRowRejectsInvalidImageName() {
    BufferedImage img = new BufferedImage(8, 2, BufferedImage.TYPE_BYTE_BINARY);
    new PplaEncoder().encodeRow("NAME_LONGER_THAN_16", img, 0);
  }
}
