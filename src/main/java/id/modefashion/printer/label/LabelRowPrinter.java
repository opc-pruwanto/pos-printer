package id.modefashion.printer.label;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure in-memory pipeline turning structured labels (or a calibration pattern) into raw PPLA wire
 * bytes for a given {@link LabelPrinterProfile}.
 *
 * <p>Layout &rarr; render each row &rarr; encode each row with name {@code L<n>} (1-based) and the
 * profile's metric lift &rarr; concatenate into one {@code byte[]} so the print queue can hand a
 * whole job to the transport in one atomic {@code write()} call. Performs no I/O.
 */
public final class LabelRowPrinter {
  public static final String CALIBRATION_IMAGE_NAME = "CALIB";

  private final LabelPrinterProfile profile;
  private final LabelRenderer renderer;
  private final PplaEncoder encoder;

  public LabelRowPrinter(LabelPrinterProfile profile) {
    if (profile == null) {
      throw new IllegalArgumentException("profile must not be null");
    }
    this.profile = profile;
    this.renderer = new LabelRenderer();
    this.encoder = new PplaEncoder(profile.imageModule(), profile.dpi());
  }

  public LabelPrinterProfile profile() {
    return profile;
  }

  /** Renders each roll row of {@code labels} into a 1-bit bitmap using the profile's geometry. */
  public List<BufferedImage> renderLabelRows(List<LabelData> labels) {
    if (labels == null) {
      throw new IllegalArgumentException("labels must not be null");
    }
    LabelGeometry geometry = profile.geometry();
    List<LabelData[]> rows = LabelLayout.rows(labels, geometry.getColumnCount());
    if (rows.isEmpty()) {
      return Collections.emptyList();
    }
    List<BufferedImage> images = new ArrayList<BufferedImage>(rows.size());
    for (LabelData[] row : rows) {
      images.add(renderer.renderRow(row, geometry));
    }
    return images;
  }

  /** Renders one calibration roll row using the profile's geometry and DPI. */
  public BufferedImage renderCalibrationRow() {
    return CalibrationPattern.render(profile.geometry(), profile.dotsPerMm());
  }

  /**
   * Encodes pre-rendered row images as {@code L1}, {@code L2}, &hellip; with the profile's lift and
   * concatenates them into one {@code byte[]}.
   */
  public byte[] encodeLabelRows(List<BufferedImage> rowImages) {
    if (rowImages == null) {
      throw new IllegalArgumentException("rowImages must not be null");
    }
    if (rowImages.isEmpty()) {
      return new byte[0];
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int liftTenthMm = profile.liftTenthMm();
    for (int i = 0; i < rowImages.size(); i++) {
      String imageName = "L" + (i + 1);
      byte[] encoded = encoder.encodeRowMetric(imageName, rowImages.get(i), liftTenthMm, 0);
      out.write(encoded, 0, encoded.length);
    }
    return out.toByteArray();
  }

  /**
   * Lays out, renders, and encodes {@code labels} into one concatenated PPLA {@code byte[]}.
   */
  public byte[] labelBytes(List<LabelData> labels) {
    return encodeLabelRows(renderLabelRows(labels));
  }

  /** Renders and encodes one calibration row with the profile's lift. */
  public byte[] calibrationBytes() {
    BufferedImage calibRow = renderCalibrationRow();
    return encoder.encodeRowMetric(CALIBRATION_IMAGE_NAME, calibRow, profile.liftTenthMm(), 0);
  }
}
