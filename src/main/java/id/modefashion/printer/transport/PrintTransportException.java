package id.modefashion.printer.transport;

/**
 * Checked exception raised when writing raw bytes to an OS print queue fails.
 *
 * <p>Carries a typed {@link Kind} so callers (such as {@code LabelJobQueue}) can distinguish
 * retryable queue/printer availability failures from deterministic write/format failures without
 * inspecting OS-specific exception message text.
 */
public class PrintTransportException extends Exception {

  /** Typed failure classification for raw print transport errors. */
  public enum Kind {
    /** The configured print queue name was not found on the OS (never falls back to default). */
    QUEUE_NOT_FOUND,
    /** The print queue, printer, or OS print spooler is unavailable, paused, or hit an I/O fault. */
    UNAVAILABLE,
    /** Deterministic write/document rejection (e.g. unsupported flavor or request attributes). */
    WRITE_FAILED
  }

  private final Kind kind;

  public PrintTransportException(String message) {
    this(Kind.WRITE_FAILED, message, null);
  }

  public PrintTransportException(String message, Throwable cause) {
    this(Kind.WRITE_FAILED, message, cause);
  }

  public PrintTransportException(Kind kind, String message) {
    this(kind, message, null);
  }

  public PrintTransportException(Kind kind, String message, Throwable cause) {
    super(message, cause);
    this.kind = (kind == null) ? Kind.WRITE_FAILED : kind;
  }

  public Kind getKind() {
    return kind;
  }

  /**
   * Returns {@code true} if this failure represents a missing or unavailable queue/printer
   * ({@link Kind#QUEUE_NOT_FOUND} or {@link Kind#UNAVAILABLE}) rather than a deterministic
   * {@link Kind#WRITE_FAILED}.
   */
  public boolean isUnavailable() {
    return kind == Kind.QUEUE_NOT_FOUND || kind == Kind.UNAVAILABLE;
  }
}
