package id.modefashion.printer.label;

import id.modefashion.printer.transport.JavaxRawPrintTransport;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.awt.image.BufferedImage;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded, single-consumer print queue for one {@link LabelPrinterProfile}.
 *
 * <p>Guarantees:
 * <ul>
 *   <li>One daemon consumer thread named {@code label-queue-<profileId>} processes jobs strictly in
 *       FIFO submission order.</li>
 *   <li>Each job is rendered and encoded into a single concatenated {@code byte[]} once, then sent
 *       in a single {@link RawPrintTransport#write(byte[])} call per attempt so concurrent jobs can
 *       never interleave rows.</li>
 *   <li>{@link #submit(QueuedJob)} returns {@code false} immediately when the bounded queue is full
 *       or shutting down (the caller replies {@code QUEUE_FULL}).</li>
 *   <li>Accepted jobs are never silently dropped: the callback runs <em>exactly once</em> on the
 *       consumer thread after {@code write()} succeeds, finally fails, or the queue shuts down.</li>
 * </ul>
 *
 * <p><b>Transport exception classification:</b> uses the typed
 * {@link PrintTransportException#getKind()} directly (no message substring matching).
 * {@link PrintTransportException.Kind#QUEUE_NOT_FOUND} and
 * {@link PrintTransportException.Kind#UNAVAILABLE} map to
 * {@link JobOutcome#CODE_PRINTER_UNAVAILABLE} and are retried according to {@link RetryPolicy};
 * {@link PrintTransportException.Kind#WRITE_FAILED} maps immediately to
 * {@link JobOutcome#CODE_PRINT_FAILED} without retry.
 */
public final class LabelJobQueue implements AutoCloseable {
  private static final Logger logger = LoggerFactory.getLogger(LabelJobQueue.class);
  private static final String SHUTDOWN_MESSAGE = "Queue shutting down";

  private static final LongSupplier MONOTONIC_MILLIS =
      new LongSupplier() {
        @Override
        public long getAsLong() {
          return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        }
      };

  static final class EncodedPayload {
    final byte[] bytes;
    final int rows;

    EncodedPayload(byte[] bytes, int rows) {
      this.bytes = bytes;
      this.rows = rows;
    }
  }

  interface PayloadEncoder {
    EncodedPayload encode(QueuedJob job);
  }

  private final LabelPrinterProfile profile;
  private final RawPrintTransport transport;
  private final PayloadEncoder payloadEncoder;
  private final RetryPolicy retryPolicy;
  private final LongSupplier clockMillis;
  private final BlockingQueue<QueuedJob> queue;
  private final Object lifecycleLock = new Object();
  private final Thread consumerThread;
  private boolean shuttingDown = false;

  /** Production constructor backed by {@link JavaxRawPrintTransport} for {@code profile.queue()}. */
  public LabelJobQueue(LabelPrinterProfile profile) {
    this(profile, new JavaxRawPrintTransport(requireProfile(profile).queue()));
  }

  /** Convenience constructor with an injected transport and default encoder, retry policy, clock. */
  public LabelJobQueue(LabelPrinterProfile profile, RawPrintTransport transport) {
    this(
        profile,
        transport,
        new LabelRowPrinter(requireProfile(profile)),
        RetryPolicy.defaults(),
        MONOTONIC_MILLIS);
  }

  /** Full constructor using a {@link Clock} for elapsed millisecond measurement. */
  public LabelJobQueue(
      LabelPrinterProfile profile,
      RawPrintTransport transport,
      LabelRowPrinter rowPrinter,
      RetryPolicy retryPolicy,
      Clock clock) {
    this(profile, transport, rowPrinter, retryPolicy, clockMillisSupplier(clock));
  }

  /** Full constructor using a {@link LongSupplier} millisecond clock/ticker. */
  public LabelJobQueue(
      LabelPrinterProfile profile,
      RawPrintTransport transport,
      LabelRowPrinter rowPrinter,
      RetryPolicy retryPolicy,
      LongSupplier clockMillis) {
    this(profile, transport, encoderFor(rowPrinter), retryPolicy, clockMillis);
  }

  LabelJobQueue(
      LabelPrinterProfile profile,
      RawPrintTransport transport,
      PayloadEncoder payloadEncoder,
      RetryPolicy retryPolicy,
      LongSupplier clockMillis) {
    this.profile = requireProfile(profile);
    if (transport == null) {
      throw new IllegalArgumentException("transport must not be null");
    }
    if (payloadEncoder == null) {
      throw new IllegalArgumentException("payloadEncoder must not be null");
    }
    if (retryPolicy == null) {
      throw new IllegalArgumentException("retryPolicy must not be null");
    }
    if (clockMillis == null) {
      throw new IllegalArgumentException("clockMillis must not be null");
    }
    this.transport = transport;
    this.payloadEncoder = payloadEncoder;
    this.retryPolicy = retryPolicy;
    this.clockMillis = clockMillis;
    this.queue = new ArrayBlockingQueue<QueuedJob>(this.profile.queueCapacity());

    this.consumerThread = new Thread(this::consumeLoop, "label-queue-" + this.profile.id());
    this.consumerThread.setDaemon(true);
    this.consumerThread.start();
  }

  /**
   * Attempts to enqueue {@code job} without blocking.
   *
   * @return {@code true} if accepted (its callback will be invoked exactly once); {@code false} if
   *         the queue is full or shutting down (callback will not be invoked).
   */
  public boolean submit(QueuedJob job) {
    if (job == null) {
      throw new IllegalArgumentException("job must not be null");
    }
    synchronized (lifecycleLock) {
      if (shuttingDown) {
        return false;
      }
      return queue.offer(job);
    }
  }

  /**
   * Initiates shutdown of this queue and stops the consumer thread.
   *
   * <p>Any jobs still queued (and any job interrupted during retry backoff) receive an
   * {@link JobOutcome#CODE_INTERNAL} outcome with message {@code "Queue shutting down"} on the
   * consumer thread. Does not block waiting for an in-flight transport write to return; use
   * {@link #awaitTermination(long, TimeUnit)} if the caller needs to wait for thread exit.
   */
  public void shutdown() {
    synchronized (lifecycleLock) {
      if (shuttingDown) {
        return;
      }
      shuttingDown = true;
    }
    consumerThread.interrupt();
  }

  @Override
  public void close() {
    shutdown();
  }

  /** Waits up to the given timeout for the consumer thread to terminate after {@link #shutdown()}. */
  public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
    if (unit == null) {
      throw new IllegalArgumentException("unit must not be null");
    }
    if (!consumerThread.isAlive()) {
      return true;
    }
    long millis = Math.max(0L, unit.toMillis(timeout));
    consumerThread.join(millis);
    return !consumerThread.isAlive();
  }

  public boolean isShutdown() {
    synchronized (lifecycleLock) {
      return shuttingDown;
    }
  }

  public LabelPrinterProfile profile() {
    return profile;
  }

  public int capacity() {
    return profile.queueCapacity();
  }

  public int queueSize() {
    return queue.size();
  }

  /**
   * Determines whether {@code ex} indicates an unavailable queue/printer
   * ({@link JobOutcome#CODE_PRINTER_UNAVAILABLE}, retryable) vs. another write failure
   * ({@link JobOutcome#CODE_PRINT_FAILED}, non-retryable), based strictly on its typed
   * {@link PrintTransportException.Kind}.
   */
  public static boolean isPrinterUnavailable(PrintTransportException ex) {
    return ex != null && ex.isUnavailable();
  }

  private void consumeLoop() {
    try {
      while (!isShutdown()) {
        QueuedJob job;
        try {
          job = queue.take();
        } catch (InterruptedException e) {
          if (isShutdown()) {
            break;
          }
          Thread.currentThread().interrupt();
          break;
        }
        if (isShutdown()) {
          deliverOutcome(
              job, JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE), 0, 0L);
          break;
        }
        processJob(job);
      }
    } finally {
      drainRemainingOnShutdown();
    }
  }

  private void processJob(QueuedJob job) {
    long startMs = clockMillis.getAsLong();
    int labelCount = job.labels().size();
    if (logger.isDebugEnabled()) {
      logger.debug(
          "Processing label job jobId={} profile={} type={} labels={}",
          job.jobId(),
          profile.id(),
          job.type(),
          job.labels());
    }

    EncodedPayload payload;
    try {
      payload = payloadEncoder.encode(job);
    } catch (Throwable t) {
      long elapsedMs = elapsedMillis(startMs);
      String msg =
          (t.getMessage() == null || t.getMessage().trim().isEmpty())
              ? "Failed to render or encode label job"
              : "Failed to render or encode label job: " + t.getMessage().trim();
      logger.error(
          "Label job render/encode failed jobId={} profile={} code={}",
          LabelProtocol.sanitizeForLog(job.jobId()),
          profile.id(),
          JobOutcome.CODE_INTERNAL,
          t);
      deliverOutcome(job, JobOutcome.error(JobOutcome.CODE_INTERNAL, msg), 0, elapsedMs);
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      return;
    }

    int rows = payload.rows;
    byte[] bytes = payload.bytes;
    int maxAttempts = retryPolicy.maxAttempts();

    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        transport.write(bytes);
        long elapsedMs = elapsedMillis(startMs);
        deliverOutcome(job, JobOutcome.ok(rows, labelCount, elapsedMs), rows, elapsedMs);
        return;
      } catch (PrintTransportException e) {
        boolean unavailable = isPrinterUnavailable(e);
        String detail = formatTransportMessage(e);
        if (!unavailable) {
          long elapsedMs = elapsedMillis(startMs);
          logger.error(
              "Label job write failed jobId={} profile={} queue={} code={}: {}",
              job.jobId(),
              profile.id(),
              profile.queue(),
              JobOutcome.CODE_PRINT_FAILED,
              detail,
              e);
          deliverOutcome(
              job, JobOutcome.error(JobOutcome.CODE_PRINT_FAILED, detail), rows, elapsedMs);
          return;
        }
        if (attempt < maxAttempts) {
          if (isShutdown()) {
            long elapsedMs = elapsedMillis(startMs);
            logger.warn(
                "Label job aborted during shutdown jobId={} profile={} code={}",
                job.jobId(),
                profile.id(),
                JobOutcome.CODE_INTERNAL);
            deliverOutcome(
                job,
                JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE),
                rows,
                elapsedMs);
            return;
          }
          int retryIndex = attempt - 1;
          long backoffMs = retryPolicy.backoffMillisForRetry(retryIndex);
          logger.warn(
              "Label print attempt {}/{} failed ({}) for jobId={} profile={} queue={}; "
                  + "retrying in {} ms: {}",
              attempt,
              maxAttempts,
              JobOutcome.CODE_PRINTER_UNAVAILABLE,
              job.jobId(),
              profile.id(),
              profile.queue(),
              backoffMs,
              detail);
          try {
            retryPolicy.sleepBeforeRetry(retryIndex);
          } catch (InterruptedException ie) {
            long elapsedMs = elapsedMillis(startMs);
            boolean shutdownNow = isShutdown();
            if (!shutdownNow) {
              Thread.currentThread().interrupt();
            }
            String reason =
                shutdownNow ? SHUTDOWN_MESSAGE : "Interrupted while retrying print job";
            logger.warn(
                "Label job retry interrupted jobId={} profile={} code={}: {}",
                job.jobId(),
                profile.id(),
                JobOutcome.CODE_INTERNAL,
                reason);
            deliverOutcome(
                job, JobOutcome.error(JobOutcome.CODE_INTERNAL, reason), rows, elapsedMs);
            return;
          }
        } else {
          long elapsedMs = elapsedMillis(startMs);
          logger.warn(
              "Label job exhausted {} attempts jobId={} profile={} queue={} code={}: {}",
              maxAttempts,
              job.jobId(),
              profile.id(),
              profile.queue(),
              JobOutcome.CODE_PRINTER_UNAVAILABLE,
              detail);
          deliverOutcome(
              job,
              JobOutcome.error(JobOutcome.CODE_PRINTER_UNAVAILABLE, detail),
              rows,
              elapsedMs);
          return;
        }
      } catch (Throwable t) {
        long elapsedMs = elapsedMillis(startMs);
        String msg =
            (t.getMessage() == null || t.getMessage().trim().isEmpty())
                ? "Unexpected transport error"
                : "Unexpected transport error: " + t.getMessage().trim();
        logger.error(
            "Unexpected error writing label job jobId={} profile={} queue={} code={}",
            LabelProtocol.sanitizeForLog(job.jobId()),
            profile.id(),
            profile.queue(),
            JobOutcome.CODE_INTERNAL,
            t);
        deliverOutcome(job, JobOutcome.error(JobOutcome.CODE_INTERNAL, msg), rows, elapsedMs);
        if (t instanceof VirtualMachineError) {
          throw (VirtualMachineError) t;
        }
        return;
      }
    }
  }

  private void drainRemainingOnShutdown() {
    List<QueuedJob> remaining = new ArrayList<QueuedJob>();
    synchronized (lifecycleLock) {
      shuttingDown = true;
      queue.drainTo(remaining);
    }
    for (QueuedJob job : remaining) {
      deliverOutcome(job, JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE), 0, 0L);
    }
  }

  private void deliverOutcome(QueuedJob job, JobOutcome outcome, int rows, long elapsedMs) {
    String outcomeCode = outcome.isOk() ? "OK" : outcome.code();
    logger.info(
        "Label job finished jobId={} profile={} labels={} rows={} ms={} outcome={}",
        LabelProtocol.sanitizeForLog(job.jobId()),
        profile.id(),
        job.labels().size(),
        rows,
        elapsedMs,
        outcomeCode);
    try {
      job.callback().accept(outcome);
    } catch (Throwable t) {
      logger.error(
          "Label job callback threw exception jobId={} profile={}",
          LabelProtocol.sanitizeForLog(job.jobId()),
          profile.id(),
          t);
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
    }
  }

  private long elapsedMillis(long startMs) {
    long delta = clockMillis.getAsLong() - startMs;
    return delta < 0L ? 0L : delta;
  }

  private String formatTransportMessage(PrintTransportException ex) {
    String msg = ex.getMessage();
    Throwable cause = ex.getCause();
    String causeMsg = (cause == null) ? null : cause.getMessage();
    if (msg == null || msg.trim().isEmpty()) {
      if (causeMsg != null && !causeMsg.trim().isEmpty()) {
        return causeMsg.trim();
      }
      return "Print transport failed for queue '" + profile.queue() + "'";
    }
    String trimmedMsg = msg.trim();
    if (causeMsg != null
        && !causeMsg.trim().isEmpty()
        && !trimmedMsg.contains(causeMsg.trim())) {
      return trimmedMsg + ": " + causeMsg.trim();
    }
    return trimmedMsg;
  }

  private static LabelPrinterProfile requireProfile(LabelPrinterProfile profile) {
    if (profile == null) {
      throw new IllegalArgumentException("profile must not be null");
    }
    return profile;
  }

  private static LongSupplier clockMillisSupplier(final Clock clock) {
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    return new LongSupplier() {
      @Override
      public long getAsLong() {
        return clock.millis();
      }
    };
  }

  private static PayloadEncoder encoderFor(final LabelRowPrinter rowPrinter) {
    if (rowPrinter == null) {
      throw new IllegalArgumentException("rowPrinter must not be null");
    }
    return new PayloadEncoder() {
      @Override
      public EncodedPayload encode(QueuedJob job) {
        if (job.type() == QueuedJob.Type.CALIBRATE) {
          return new EncodedPayload(rowPrinter.calibrationBytes(), 1);
        }
        List<BufferedImage> rowImages = rowPrinter.renderLabelRows(job.labels());
        byte[] bytes = rowPrinter.encodeLabelRows(rowImages);
        return new EncodedPayload(bytes, rowImages.size());
      }
    };
  }
}
