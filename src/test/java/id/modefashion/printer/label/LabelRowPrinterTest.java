package id.modefashion.printer.label;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class LabelRowPrinterTest {

  @Test
  public void threeLabelsEncodesTwoRowsNamedL1AndL2Concatenated() {
    LabelPrinterProfile profile = LabelPrinterProfile.defaults("argox1", "ARGOX_RAW");
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    List<LabelData> labels = LabelPreviewDump.pd2SampleLabels();

    byte[] actual = rowPrinter.labelBytes(labels);

    // Build expected bytes directly from layout + renderer + encoder.
    LabelGeometry geometry = profile.geometry();
    List<LabelData[]> rows = LabelLayout.rows(labels, geometry.getColumnCount());
    assertEquals(2, rows.size());

    LabelRenderer renderer = new LabelRenderer();
    PplaEncoder encoder = new PplaEncoder(profile.imageModule(), profile.dpi());
    BufferedImage row1Img = renderer.renderRow(rows.get(0), geometry);
    BufferedImage row2Img = renderer.renderRow(rows.get(1), geometry);

    // Default lift 1.5 mm at 203 dpi (8 dots/mm) = 12 dots = 15 tenth-mm.
    byte[] row1Bytes = encoder.encodeRow("L1", row1Img, 12);
    byte[] row2Bytes = encoder.encodeRow("L2", row2Img, 12);

    ByteArrayOutputStream expectedOut = new ByteArrayOutputStream(row1Bytes.length + row2Bytes.length);
    expectedOut.write(row1Bytes, 0, row1Bytes.length);
    expectedOut.write(row2Bytes, 0, row2Bytes.length);
    byte[] expected = expectedOut.toByteArray();

    assertEquals(row1Bytes.length + row2Bytes.length, actual.length);
    assertArrayEquals(expected, actual);

    String ascii = new String(actual, StandardCharsets.ISO_8859_1);
    assertTrue(ascii.contains("\u0002xAGL1\r\n"));
    assertTrue(ascii.contains("\u0002IAbL1\rBM"));
    assertTrue(ascii.contains("1Y1100000150000L1\r\n"));
    assertTrue(ascii.contains("\u0002xAGL2\r\n"));
    assertTrue(ascii.contains("\u0002IAbL2\rBM"));
    assertTrue(ascii.contains("1Y1100000150000L2\r\n"));
    assertFalse(ascii.contains("L3"));
  }

  @Test
  public void calibrationBytesUsesProfileGeometryLiftAndModule() {
    LabelPrinterProfile custom =
        new LabelPrinterProfile(
            "argox2",
            "ARGOX_KITCHEN",
            "ppla",
            203,
            LabelGeometry.defaults(),
            2.0,
            'D',
            10);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(custom);

    byte[] actual = rowPrinter.calibrationBytes();

    BufferedImage expectedImg = CalibrationPattern.render(custom.geometry(), custom.dotsPerMm());
    byte[] expected =
        new PplaEncoder('D', 203)
            .encodeRowMetric(LabelRowPrinter.CALIBRATION_IMAGE_NAME, expectedImg, 20, 0);

    assertArrayEquals(expected, actual);

    String ascii = new String(actual, StandardCharsets.ISO_8859_1);
    assertTrue(ascii.contains("\u0002xDGCALIB\r\n"));
    assertTrue(ascii.contains("\u0002IDbCALIB\rBM"));
    assertTrue(ascii.contains("1Y1100000200000CALIB\r\n"));
  }

  @Test
  public void emptyLabelListReturnsEmptyByteArray() {
    LabelRowPrinter rowPrinter =
        new LabelRowPrinter(LabelPrinterProfile.defaults("argox1", "ARGOX_RAW"));

    byte[] actual = rowPrinter.labelBytes(Collections.<LabelData>emptyList());
    assertEquals(0, actual.length);
  }
}
