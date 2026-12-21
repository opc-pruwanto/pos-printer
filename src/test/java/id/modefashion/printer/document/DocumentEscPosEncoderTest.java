package id.modefashion.printer.document;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import org.junit.Test;

public class DocumentEscPosEncoderTest {
  private final DocumentEscPosEncoder encoder = new DocumentEscPosEncoder();

  private static DocumentJob job(DocumentKind kind, int width, int copies, DocumentLine... lines) {
    return new DocumentJob(
        "job-1", "receipt-printer", new DocumentData(kind, width, Arrays.asList(lines), copies));
  }

  private static int count(byte[] haystack, byte[] needle) {
    int count = 0;
    for (int i = 0; i <= haystack.length - needle.length; i++) {
      boolean match = true;
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          match = false;
          break;
        }
      }
      if (match) {
        count++;
        i += needle.length - 1;
      }
    }
    return count;
  }

  private static int indexOf(byte[] haystack, byte[] needle) {
    for (int i = 0; i <= haystack.length - needle.length; i++) {
      boolean match = true;
      for (int j = 0; j < needle.length; j++) {
        if (haystack[i + j] != needle[j]) {
          match = false;
          break;
        }
      }
      if (match) {
        return i;
      }
    }
    return -1;
  }

  private static byte[] bytesWithLine(String text, DocumentLineStyle style) {
    DocumentEscPosEncoder encoder = new DocumentEscPosEncoder();
    return encoder
        .encode(job(DocumentKind.RECEIPT, 42, 1, new DocumentLine(text, style)))
        .bytes();
  }

  @Test
  public void encodesInitCodepageStyleTextFeedAndCut() {
    byte[] out =
        encoder
            .encode(
                job(
                    DocumentKind.RECEIPT,
                    42,
                    1,
                    new DocumentLine("      *** COPY / REPRINT ***", DocumentLineStyle.LARGE),
                    new DocumentLine("Meja 12", DocumentLineStyle.BOLD),
                    new DocumentLine("Total 25.000", DocumentLineStyle.NORMAL)))
            .bytes();

    // Stream starts with initialize (ESC @) and code page 0 (PC437).
    assertArrayEquals(new byte[] {0x1B, 0x40, 0x1B, 0x74, 0x00}, Arrays.copyOf(out, 5));

    ByteArrayOutputStream expected = new ByteArrayOutputStream();
    expected.write(0x1B); expected.write(0x40);
    expected.write(0x1B); expected.write(0x74); expected.write(0x00);
    expected.write(0x1B); expected.write(0x21); expected.write(0x18);
    writeAscii(expected, "      *** COPY / REPRINT ***");
    expected.write(0x0A);
    expected.write(0x1B); expected.write(0x21); expected.write(0x08);
    writeAscii(expected, "Meja 12");
    expected.write(0x0A);
    expected.write(0x1B); expected.write(0x21); expected.write(0x00);
    writeAscii(expected, "Total 25.000");
    expected.write(0x0A);
    expected.write(0x1B); expected.write(0x21); expected.write(0x00); // reset mode
    expected.write(0x1B); expected.write(0x64); expected.write(0x04); // feed 4 lines
    expected.write(0x1D); expected.write(0x56); expected.write(0x00); // full cut
    assertArrayEquals(expected.toByteArray(), out);
  }

  private static void writeAscii(ByteArrayOutputStream out, String text) {
    byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    out.write(bytes, 0, bytes.length);
  }

  @Test
  public void mapsStylesToModeBytesWithoutDoubleWidth() {
    byte[] normal = bytesWithLine("x", DocumentLineStyle.NORMAL);
    byte[] bold = bytesWithLine("x", DocumentLineStyle.BOLD);
    byte[] large = bytesWithLine("x", DocumentLineStyle.LARGE);

    assertTrue(indexOf(normal, new byte[] {0x1B, 0x21, 0x00}) >= 0);
    assertTrue(indexOf(bold, new byte[] {0x1B, 0x21, 0x08}) >= 0);
    assertTrue(indexOf(large, new byte[] {0x1B, 0x21, 0x18}) >= 0);
    // Large is emphasized + double-height only; double-width bit (0x20) would wrap 42-col banner.
    assertTrue(indexOf(large, new byte[] {0x1B, 0x21, 0x38}) < 0);
  }

  @Test
  public void preservesLeadingSpacesAndPrintsEmptyLinesAsLineFeed() {
    byte[] out =
        encoder
            .encode(
                job(
                    DocumentKind.BILL,
                    42,
                    1,
                    new DocumentLine("  right aligned  ", DocumentLineStyle.NORMAL),
                    new DocumentLine("", DocumentLineStyle.NORMAL)))
            .bytes();
    assertTrue(indexOf(out, "  right aligned  \n".getBytes(java.nio.charset.StandardCharsets.US_ASCII)) >= 0);
    // Empty line still emits style command + LF (one row).
    assertTrue(indexOf(out, new byte[] {0x1B, 0x21, 0x00, 0x0A}) >= 0);
    assertEquals(2, encoder.encode(job(DocumentKind.BILL, 42, 1,
        new DocumentLine("a", DocumentLineStyle.NORMAL), new DocumentLine("", DocumentLineStyle.NORMAL))).rows());
  }

  @Test
  public void encodesNonAsciiTextUsingPc437() {
    byte[] out = bytesWithLine("Café ·", DocumentLineStyle.NORMAL);
    // 'é' is 0x82 and middle dot '·' is 0xFA in PC437.
    assertTrue(indexOf(out, new byte[] {'C', 'a', 'f', (byte) 0x82}) >= 0);
    assertTrue(indexOf(out, new byte[] {(byte) 0xFA}) >= 0);
  }

  @Test
  public void repeatsSelfContainedStreamPerCopyWithCutEachTimeAndCountsRows() {
    EncodedDocument encoded =
        encoder.encode(
            job(
                DocumentKind.TICKET,
                42,
                3,
                new DocumentLine("BAR", DocumentLineStyle.LARGE),
                new DocumentLine("1x Kopi", DocumentLineStyle.NORMAL)));
    byte[] out = encoded.bytes();

    byte[] init = new byte[] {0x1B, 0x40};
    byte[] cut = new byte[] {0x1D, 0x56, 0x00};
    assertEquals(3, count(out, init));
    assertEquals(3, count(out, cut));
    assertEquals(3, count(out, "1x Kopi\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
    assertEquals(6, encoded.rows());
    assertEquals(out.length, encoded.length());
  }

  @Test
  public void neverEmitsCashDrawerKickPulse() {
    byte[] out =
        encoder
            .encode(
                job(
                    DocumentKind.RECEIPT,
                    42,
                    2,
                    new DocumentLine("Total 25.000", DocumentLineStyle.NORMAL)))
            .bytes();
    // ESC p is cash-drawer kick; controlled reprints must never open the drawer.
    assertTrue(indexOf(out, new byte[] {0x1B, 0x70}) < 0);
  }

  @Test
  public void encodedBytesAreDefensivelyCopied() {
    EncodedDocument encoded = encoder.encode(job(DocumentKind.RECEIPT, 42, 1,
        new DocumentLine("x", DocumentLineStyle.NORMAL)));
    byte[] first = encoded.bytes();
    first[0] = 0x7F;
    assertEquals(0x1B, encoded.bytes()[0]);
  }

  @Test
  public void rejectsNullJob() {
    try {
      encoder.encode(null);
      fail("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      assertEquals("job must not be null", expected.getMessage());
    }
  }
}
