package id.modefashion.printer.label;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Validated, immutable label-printing request parsed from protocol v1 (spec §4.1–§4.2).
 *
 * <p>Authentication tokens are validated during parsing and are intentionally never stored on
 * {@code LabelJob} or included in {@link #toString()}.
 */
public final class LabelJob {
  /** Protocol v1 request type. */
  public enum Type {
    LABEL,
    CALIBRATE
  }

  private final Type type;
  private final String jobId;
  private final String printerId;
  private final List<LabelData> labels;

  /**
   * Creates a validated {@link LabelJob}.
   *
   * @param type      request type ({@link Type#LABEL} or {@link Type#CALIBRATE})
   * @param jobId     non-blank job identifier
   * @param printerId non-blank target printer profile id
   * @param labels    non-empty label list for {@link Type#LABEL}; {@code null} or empty for
   *                  {@link Type#CALIBRATE}
   */
  public LabelJob(Type type, String jobId, String printerId, List<LabelData> labels) {
    if (type == null) {
      throw new IllegalArgumentException("type must not be null");
    }
    if (jobId == null || jobId.trim().isEmpty()) {
      throw new IllegalArgumentException("jobId must not be null or blank");
    }
    if (printerId == null || printerId.trim().isEmpty()) {
      throw new IllegalArgumentException("printerId must not be null or blank");
    }

    if (type == Type.CALIBRATE) {
      if (labels != null && !labels.isEmpty()) {
        throw new IllegalArgumentException("calibrate job must not contain labels");
      }
      this.labels = Collections.emptyList();
    } else {
      if (labels == null || labels.isEmpty()) {
        throw new IllegalArgumentException("label job must contain at least one label");
      }
      List<LabelData> copy = new ArrayList<LabelData>(labels.size());
      for (int i = 0; i < labels.size(); i++) {
        LabelData item = labels.get(i);
        if (item == null) {
          throw new IllegalArgumentException("labels[" + i + "] must not be null");
        }
        copy.add(item);
      }
      this.labels = Collections.unmodifiableList(copy);
    }

    this.type = type;
    this.jobId = jobId;
    this.printerId = printerId;
  }

  /** Creates a {@link Type#LABEL} job. */
  public static LabelJob label(String jobId, String printerId, List<LabelData> labels) {
    return new LabelJob(Type.LABEL, jobId, printerId, labels);
  }

  /** Creates a {@link Type#CALIBRATE} job with an empty label list. */
  public static LabelJob calibrate(String jobId, String printerId) {
    return new LabelJob(Type.CALIBRATE, jobId, printerId, Collections.<LabelData>emptyList());
  }

  public Type getType() {
    return type;
  }

  public String getJobId() {
    return jobId;
  }

  public String getPrinterId() {
    return printerId;
  }

  /** Returns an unmodifiable list of labels (always empty for {@link Type#CALIBRATE}). */
  public List<LabelData> getLabels() {
    return labels;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof LabelJob)) {
      return false;
    }
    LabelJob other = (LabelJob) o;
    return type == other.type
        && jobId.equals(other.jobId)
        && printerId.equals(other.printerId)
        && labels.equals(other.labels);
  }

  @Override
  public int hashCode() {
    return Objects.hash(type, jobId, printerId, labels);
  }

  @Override
  public String toString() {
    // Omit label contents (spec §5: label text not logged above DEBUG) and never hold a token.
    return "LabelJob{"
        + "type=" + type
        + ", jobId='" + jobId + '\''
        + ", printerId='" + printerId + '\''
        + ", labelCount=" + labels.size()
        + '}';
  }
}
