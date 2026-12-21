package id.modefashion.printer.document;

import id.modefashion.printer.label.JobOutcome;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.JavaxRawPrintTransport;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Bounded, single-consumer print queue for one {@link DocumentPrinterProfile}.
 *
 * <p>Mirrors the reliability guarantees of {@code LabelJobQueue}: one daemon consumer thread named
 * {@code document-queue-<profileId>} processes jobs strictly FIFO; each job is rendered into one
 * concatenated ESC/POS {@code byte[]} and sent in a single write per attempt so concurrent jobs
 * cannot interleave; {@link #submit(DocumentJob, Consumer)} returns {@code false} immediately when
 * the bounded queue is full or shutting down ({@code QUEUE_FULL}); and every accepted job's
 * callback runs exactly once after success, terminal failure, or shutdown drain.
 *
 * <p>Transport failures are classified by typed {@link PrintTransportException.Kind}:
 * {@code QUEUE_NOT_FOUND}/{@code UNAVAILABLE} map to {@code PRINTER_UNAVAILABLE} and are retried
 * using {@link RetryPolicy}; {@code WRITE_FAILED} maps immediately to {@code PRINT_FAILED} without
 * retrying.
 */
public final class DocumentJobQueue implements AutoCloseable {
  private static final Logger logger = LoggerFactory.getLogger(DocumentJobQueue.class);
  private static final String SHUTDOWN_MESSAGE = "Queue shutting down";

  private static final LongSupplier MONOTONIC_MILLIS =
      new LongSupplier() {
        @Override
        public long getAsLong() {
          return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
        }
      };

  /** Renders one document job into ESC/POS bytes. */
  public interface PayloadEncoder {
    EncodedDocument encode(DocumentJob job);
  }

  private static final class QueuedDocumentJob {
    final DocumentJob job;
    final Consumer<JobOutcome> callback;

    QueuedDocumentJob(DocumentJob job, Consumer<JobOutcome> callback) {
      this.job = job;
      this.callback = callback;
    }
  }

  private final DocumentPrinterProfile profile;
  private final RawPrintTransport transport;
  private final PayloadEncoder payloadEncoder;
  private final RetryPolicy retryPolicy;
  private final LongSupplier clockMillis;
  private final BlockingQueue<QueuedDocumentJob> queue;
  private final Object lifecycleLock = new Object();
  private final Thread consumerThread;
  private boolean shuttingDown = false;

  /** Production constructor backed by {@link JavaxRawPrintTransport} for {@code profile.queue()}. */
  public DocumentJobQueue(DocumentPrinterProfile profile) {
    this(profile, new JavaxRawPrintTransport(requireProfile(profile).queue()));
  }

  /** Convenience constructor with an injected transport, default encoder/retry/clock. */
  public DocumentJobQueue(DocumentPrinterProfile profile, RawPrintTransport transport) {
    this(
        profile,
        transport,
        new DocumentEscPosEncoder()::encode,
        RetryPolicy.defaults(),
        MONOTONIC_MILLIS);
  }

  /** Full constructor using a {@link LongSupplier} millisecond clock/ticker. */
  public DocumentJobQueue(
      DocumentPrinterProfile profile,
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
    this.queue = new ArrayBlockingQueue<QueuedDocumentJob>(this.profile.queueCapacity());

    this.consumerThread = new Thread(this::consumeLoop, "document-queue-" + this.profile.id());
    this.consumerThread.setDaemon(true);
    this.consumerThread.start();
  }

  /**
   * Attempts to enqueue a job without blocking.
   *
   * @return {@code true} if accepted (callback will be invoked exactly once); {@code false} if the
   *         queue is full or shutting down (callback will not be invoked).
   */
  public boolean submit(DocumentJob job, Consumer<JobOutcome> callback) {
    if (job == null) {
      throw new IllegalArgumentException("job must not be null");
    }
    if (callback == null) {
      throw new IllegalArgumentException("callback must not be null");
    }
    QueuedDocumentJob queued = new QueuedDocumentJob(job, callback);
    synchronized (lifecycleLock) {
      if (shuttingDown) {
        return false;
      }
      return queue.offer(queued);
    }
  }

  /** Initiates shutdown; queued jobs receive {@code INTERNAL "Queue shutting down"}. */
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

  public DocumentPrinterProfile profile() {
    return profile;
  }

  public int capacity() {
    return profile.queueCapacity();
  }

  public int queueSize() {
    return queue.size();
  }

  /** Returns {@code true} when a transport error indicates a retryable unavailable printer. */
  public static boolean isPrinterUnavailable(PrintTransportException ex) {
    return ex != null && ex.isUnavailable();
  }

  private void consumeLoop() {
    try {
      while (!isShutdown()) {
        QueuedDocumentJob queued;
        try {
          queued = queue.take();
        } catch (InterruptedException e) {
          if (isShutdown()) {
            break;
          }
          Thread.currentThread().interrupt();
          break;
        }
        if (isShutdown()) {
          deliverOutcome(
              queued, JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE), 0, 0L);
          break;
        }
        processJob(queued);
      }
    } finally {
      drainRemainingOnShutdown();
    }
  }

  private void processJob(QueuedDocumentJob queued) {
    DocumentJob job = queued.job;
    long startMs = clockMillis.getAsLong();
    int lineCount = job.document().lines().size();
    if (logger.isDebugEnabled()) {
      logger.debug(
          "Processing document job jobId={} profile={} kind={} lines={} copies={}",
          LabelProtocol.sanitizeForLog(job.jobId()),
          profile.id(),
          job.document().kind(),
          lineCount,
          job.document().copies());
    }

    EncodedDocument payload;
    try {
      payload = payloadEncoder.encode(job);
    } catch (Throwable t) {
      long elapsedMs = elapsedMillis(startMs);
      String msg =
          (t.getMessage() == null || t.getMessage().trim().isEmpty())
              ? "Failed to render or encode document job"
              : "Failed to render or encode document job: " + t.getMessage().trim();
      logger.error(
          "Document job render/encode failed jobId={} profile={} code={}",
          LabelProtocol.sanitizeForLog(job.jobId()),
          profile.id(),
          JobOutcome.CODE_INTERNAL,
          t);
      deliverOutcome(queued, JobOutcome.error(JobOutcome.CODE_INTERNAL, msg), 0, elapsedMs);
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      return;
    }

    int rows = payload.rows();
    byte[] bytes = payload.bytes();
    int maxAttempts = retryPolicy.maxAttempts();

    for (int attempt = 1; attempt <= maxAttempts; attempt++) {
      try {
        transport.write(bytes);
        long elapsedMs = elapsedMillis(startMs);
        deliverOutcome(queued, JobOutcome.ok(rows, 0, elapsedMs), rows, elapsedMs);
        return;
      } catch (PrintTransportException e) {
        boolean unavailable = isPrinterUnavailable(e);
        String detail = formatTransportMessage(e);
        if (!unavailable) {
          long elapsedMs = elapsedMillis(startMs);
          logger.error(
              "Document job write failed jobId={} profile={} queue={} code={}: {}",
              LabelProtocol.sanitizeForLog(job.jobId()),
              profile.id(),
              profile.queue(),
              JobOutcome.CODE_PRINT_FAILED,
              detail,
              e);
          deliverOutcome(
              queued, JobOutcome.error(JobOutcome.CODE_PRINT_FAILED, detail), rows, elapsedMs);
          return;
        }
        if (attempt < maxAttempts) {
          if (isShutdown()) {
            long elapsedMs = elapsedMillis(startMs);
            logger.warn(
                "Document job aborted during shutdown jobId={} profile={} code={}",
                LabelProtocol.sanitizeForLog(job.jobId()),
                profile.id(),
                JobOutcome.CODE_INTERNAL);
            deliverOutcome(
                queued,
                JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE),
                rows,
                elapsedMs);
            return;
          }
          int retryIndex = attempt - 1;
          long backoffMs = retryPolicy.backoffMillisForRetry(retryIndex);
          logger.warn(
              "Document print attempt {}/{} failed ({}) for jobId={} profile={} queue={}; "
                  + "retrying in {} ms: {}",
              attempt,
              maxAttempts,
              JobOutcome.CODE_PRINTER_UNAVAILABLE,
              LabelProtocol.sanitizeForLog(job.jobId()),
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
                shutdownNow ? SHUTDOWN_MESSAGE : "Interrupted while retrying document job";
            logger.warn(
                "Document job retry interrupted jobId={} profile={} code={}: {}",
                LabelProtocol.sanitizeForLog(job.jobId()),
                profile.id(),
                JobOutcome.CODE_INTERNAL,
                reason);
            deliverOutcome(
                queued, JobOutcome.error(JobOutcome.CODE_INTERNAL, reason), rows, elapsedMs);
            return;
          }
        } else {
          long elapsedMs = elapsedMillis(startMs);
          logger.warn(
              "Document job exhausted {} attempts jobId={} profile={} queue={} code={}: {}",
              maxAttempts,
              LabelProtocol.sanitizeForLog(job.jobId()),
              profile.id(),
              profile.queue(),
              JobOutcome.CODE_PRINTER_UNAVAILABLE,
              detail);
          deliverOutcome(
              queued,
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
            "Unexpected error writing document job jobId={} profile={} queue={} code={}",
            LabelProtocol.sanitizeForLog(job.jobId()),
            profile.id(),
            profile.queue(),
            JobOutcome.CODE_INTERNAL,
            t);
        deliverOutcome(queued, JobOutcome.error(JobOutcome.CODE_INTERNAL, msg), rows, elapsedMs);
        if (t instanceof VirtualMachineError) {
          throw (VirtualMachineError) t;
        }
        return;
      }
    }
  }

  private void drainRemainingOnShutdown() {
    List<QueuedDocumentJob> remaining = new ArrayList<QueuedDocumentJob>();
    synchronized (lifecycleLock) {
      shuttingDown = true;
      queue.drainTo(remaining);
    }
    for (QueuedDocumentJob queued : remaining) {
      deliverOutcome(queued, JobOutcome.error(JobOutcome.CODE_INTERNAL, SHUTDOWN_MESSAGE), 0, 0L);
    }
  }

  private void deliverOutcome(
      QueuedDocumentJob queued, JobOutcome outcome, int rows, long elapsedMs) {
    String outcomeCode = outcome.isOk() ? "OK" : outcome.code();
    logger.info(
        "Document job finished jobId={} profile={} kind={} lines={} rows={} ms={} outcome={}",
        LabelProtocol.sanitizeForLog(queued.job.jobId()),
        profile.id(),
        queued.job.document().kind(),
        queued.job.document().lines().size(),
        rows,
        elapsedMs,
        outcomeCode);
    try {
      queued.callback.accept(outcome);
    } catch (Throwable t) {
      logger.error(
          "Document job callback threw exception jobId={} profile={}",
          LabelProtocol.sanitizeForLog(queued.job.jobId()),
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

  private static DocumentPrinterProfile requireProfile(DocumentPrinterProfile profile) {
    if (profile == null) {
      throw new IllegalArgumentException("profile must not be null");
    }
    return profile;
  }
}
