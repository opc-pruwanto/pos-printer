package id.modefashion.printer.label;

import java.util.Objects;

/**
 * Immutable result delivered to a {@link QueuedJob}'s callback after the print queue finishes
 * handling the job (either handed off to the spooler or failed).
 */
public final class JobOutcome {
  public static final String CODE_PRINTER_UNAVAILABLE = "PRINTER_UNAVAILABLE";
  public static final String CODE_PRINT_FAILED = "PRINT_FAILED";
  public static final String CODE_QUEUE_FULL = "QUEUE_FULL";
  public static final String CODE_INTERNAL = "INTERNAL";

  private final boolean ok;
  private final int rows;
  private final int labels;
  private final long ms;
  private final String code;
  private final String message;

  private JobOutcome(
      boolean ok, int rows, int labels, long ms, String code, String message) {
    this.ok = ok;
    this.rows = rows;
    this.labels = labels;
    this.ms = ms;
    this.code = code;
    this.message = message;
  }

  /** Creates a successful outcome recording rendered row count, label count, and elapsed ms. */
  public static JobOutcome ok(int rows, int labels, long ms) {
    if (rows < 0) {
      throw new IllegalArgumentException("rows must be >= 0, got " + rows);
    }
    if (labels < 0) {
      throw new IllegalArgumentException("labels must be >= 0, got " + labels);
    }
    if (ms < 0L) {
      throw new IllegalArgumentException("ms must be >= 0, got " + ms);
    }
    return new JobOutcome(true, rows, labels, ms, null, null);
  }

  /** Creates an error outcome with a protocol v1 error code and human-readable message. */
  public static JobOutcome error(String code, String message) {
    if (code == null || code.trim().isEmpty()) {
      throw new IllegalArgumentException("code must not be null or blank");
    }
    return new JobOutcome(false, 0, 0, 0L, code.trim(), message == null ? "" : message);
  }

  public boolean isOk() {
    return ok;
  }

  public int rows() {
    return rows;
  }

  public int labels() {
    return labels;
  }

  public long ms() {
    return ms;
  }

  /** Error code (e.g. {@link #CODE_PRINTER_UNAVAILABLE}), or {@code null} when {@link #isOk()}. */
  public String code() {
    return code;
  }

  /** Error detail message, or {@code null} when {@link #isOk()}. */
  public String message() {
    return message;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof JobOutcome)) {
      return false;
    }
    JobOutcome other = (JobOutcome) o;
    return ok == other.ok
        && rows == other.rows
        && labels == other.labels
        && ms == other.ms
        && Objects.equals(code, other.code)
        && Objects.equals(message, other.message);
  }

  @Override
  public int hashCode() {
    return Objects.hash(ok, rows, labels, ms, code, message);
  }

  @Override
  public String toString() {
    if (ok) {
      return "JobOutcome{status=ok, rows=" + rows + ", labels=" + labels + ", ms=" + ms + '}';
    }
    return "JobOutcome{status=error, code='" + code + "', message='" + message + "'}";
  }
}
