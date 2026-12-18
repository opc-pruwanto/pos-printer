package id.modefashion.printer.label;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Immutable work item submitted to a {@link LabelJobQueue}.
 *
 * <p>{@link #toString()} intentionally omits label text so label content is never logged above
 * DEBUG.
 */
public final class QueuedJob {

  public enum Type {
    LABEL,
    CALIBRATE
  }

  private final String jobId;
  private final Type type;
  private final List<LabelData> labels;
  private final Consumer<JobOutcome> callback;

  public QueuedJob(
      String jobId, Type type, List<LabelData> labels, Consumer<JobOutcome> callback) {
    if (jobId == null || jobId.trim().isEmpty()) {
      throw new IllegalArgumentException("jobId must not be null or blank");
    }
    if (type == null) {
      throw new IllegalArgumentException("type must not be null");
    }
    if (callback == null) {
      throw new IllegalArgumentException("callback must not be null");
    }
    this.jobId = jobId.trim();
    this.type = type;
    this.callback = callback;

    if (type == Type.LABEL) {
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
    } else {
      if (labels != null && !labels.isEmpty()) {
        throw new IllegalArgumentException("calibrate job must not contain labels");
      }
      this.labels = Collections.emptyList();
    }
  }

  /** Convenience factory for a {@link Type#LABEL} job. */
  public static QueuedJob label(
      String jobId, List<LabelData> labels, Consumer<JobOutcome> callback) {
    return new QueuedJob(jobId, Type.LABEL, labels, callback);
  }

  /** Convenience factory for a {@link Type#CALIBRATE} job. */
  public static QueuedJob calibrate(String jobId, Consumer<JobOutcome> callback) {
    return new QueuedJob(jobId, Type.CALIBRATE, Collections.<LabelData>emptyList(), callback);
  }

  public String jobId() {
    return jobId;
  }

  public Type type() {
    return type;
  }

  /** Unmodifiable list of labels (empty for {@link Type#CALIBRATE}). */
  public List<LabelData> labels() {
    return labels;
  }

  public Consumer<JobOutcome> callback() {
    return callback;
  }

  @Override
  public String toString() {
    return "QueuedJob{jobId='"
        + jobId
        + "', type="
        + type
        + ", labelCount="
        + labels.size()
        + '}';
  }
}
