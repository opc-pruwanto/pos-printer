package id.modefashion.printer.label;

import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import org.apache.commons.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates protocol v1 label and calibration requests across configured printer queues and the
 * {@code jobId} idempotency registry (spec §4, §5).
 *
 * <p>Guarantees:
 * <ul>
 *   <li>Every call to {@link #handle(String, Consumer)} and {@link #calibrate(String, Consumer)}
 *       invokes the reply callback <em>exactly once</em>.</li>
 *   <li>Authentication tokens are never logged or included in {@link #toString()}.</li>
 *   <li>Invalid printer profiles are logged at WARN and disabled; an empty {@code label.token}
 *       logs one WARN at startup and causes WebSocket requests to fail with {@code UNAUTHORIZED}
 *       while local GUI {@link #calibrate(String, Consumer)} remains usable.</li>
 * </ul>
 */
public class LabelService implements AutoCloseable {
  private static final Logger logger = LoggerFactory.getLogger(LabelService.class);

  private static final Function<LabelPrinterProfile, LabelJobQueue> DEFAULT_QUEUE_FACTORY =
      new Function<LabelPrinterProfile, LabelJobQueue>() {
        @Override
        public LabelJobQueue apply(LabelPrinterProfile profile) {
          return new LabelJobQueue(profile);
        }
      };

  private final LabelPrinterProfile.LoadResult loadResult;
  private final Map<String, LabelJobQueue> queues;
  private final JobRegistry registry;
  private final Clock clock;
  private final String disabledReason;
  private final AtomicBoolean shutdown = new AtomicBoolean(false);

  /** Loads {@code label.*} settings from {@code config} and creates a production service. */
  public static LabelService fromConfig(Configuration config) {
    return new LabelService(LabelPrinterProfile.load(config));
  }

  /**
   * Loads {@code label.*} settings from {@code config}, returning a disabled service (and logging
   * an ERROR) if any label-side initialization failure occurs so legacy receipt server startup is
   * never blocked.
   */
  public static LabelService fromConfigOrDisabled(Configuration config) {
    try {
      return fromConfig(config);
    } catch (Throwable t) {
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      logger.error(
          "Failed to initialize LabelService; label printing disabled while receipt server continues",
          t);
      return disabled("Label printing is disabled due to startup failure");
    }
  }

  /** Creates a disabled service with no printer queues that replies {@code INTERNAL} to requests. */
  public static LabelService disabled(String reason) {
    String msg =
        (reason == null || reason.trim().isEmpty())
            ? "Label printing is disabled"
            : reason.trim();
    LabelPrinterProfile.LoadResult empty =
        new LabelPrinterProfile.LoadResult(
            Collections.<String, LabelPrinterProfile>emptyMap(),
            Collections.<LabelPrinterProfile.InvalidProfile>emptyList(),
            "",
            LabelPrinterProfile.DEFAULT_MAX_LABELS);
    return new LabelService(empty, DEFAULT_QUEUE_FACTORY, new JobRegistry(Clock.systemUTC()), Clock.systemUTC(), msg);
  }

  /** Creates a production service with one {@link LabelJobQueue} per valid profile. */
  public LabelService(LabelPrinterProfile.LoadResult loadResult) {
    this(loadResult, DEFAULT_QUEUE_FACTORY, new JobRegistry(Clock.systemUTC()), Clock.systemUTC());
  }

  /** Creates a service with an injected queue factory and clock (creates a matching registry). */
  public LabelService(
      LabelPrinterProfile.LoadResult loadResult,
      Function<LabelPrinterProfile, LabelJobQueue> queueFactory,
      Clock clock) {
    this(loadResult, queueFactory, new JobRegistry(requireClock(clock)), clock);
  }

  /** Full constructor with injectable load result, queue factory, registry, and clock. */
  public LabelService(
      LabelPrinterProfile.LoadResult loadResult,
      Function<LabelPrinterProfile, LabelJobQueue> queueFactory,
      JobRegistry registry,
      Clock clock) {
    this(loadResult, queueFactory, registry, clock, null);
  }

  private LabelService(
      LabelPrinterProfile.LoadResult loadResult,
      Function<LabelPrinterProfile, LabelJobQueue> queueFactory,
      JobRegistry registry,
      Clock clock,
      String disabledReason) {
    if (loadResult == null) {
      throw new IllegalArgumentException("loadResult must not be null");
    }
    if (queueFactory == null) {
      throw new IllegalArgumentException("queueFactory must not be null");
    }
    if (registry == null) {
      throw new IllegalArgumentException("registry must not be null");
    }
    this.clock = requireClock(clock);
    this.loadResult = loadResult;
    this.registry = registry;
    this.disabledReason = disabledReason;

    if (disabledReason != null) {
      this.queues = Collections.emptyMap();
      logger.warn("LabelService initialized in disabled mode: {}", disabledReason);
      return;
    }

    for (LabelPrinterProfile.InvalidProfile invalid : loadResult.invalidProfiles()) {
      logger.warn(
          "Label printer profile '{}' disabled: {}", invalid.profileId(), invalid.reason());
    }
    if (!loadResult.hasToken()) {
      logger.warn("label printing disabled until label.token is set");
    }

    Map<String, LabelJobQueue> created = new LinkedHashMap<String, LabelJobQueue>();
    try {
      for (Map.Entry<String, LabelPrinterProfile> entry : loadResult.profiles().entrySet()) {
        LabelJobQueue queue = queueFactory.apply(entry.getValue());
        if (queue == null) {
          throw new IllegalStateException(
              "queueFactory returned null for profile '" + entry.getKey() + "'");
        }
        created.put(entry.getKey(), queue);
      }
    } catch (Throwable t) {
      for (LabelJobQueue queue : created.values()) {
        try {
          queue.shutdown();
        } catch (Throwable ignored) {
          // Best-effort cleanup of already-started queues.
        }
      }
      throw t;
    }
    this.queues = Collections.unmodifiableMap(created);

    if (this.queues.isEmpty()) {
      logger.info("LabelService initialized with no label printer profiles");
    } else {
      logger.info(
          "LabelService initialized with {} label printer profile(s): {}",
          this.queues.size(),
          this.queues.keySet());
    }
  }

  /**
   * Handles a protocol v1 WebSocket text frame and invokes {@code reply} exactly once with a
   * protocol v1 JSON reply.
   */
  public void handle(String message, Consumer<String> reply) {
    if (reply == null) {
      throw new IllegalArgumentException("reply must not be null");
    }
    if (disabledReason != null) {
      onceReply(reply, null)
          .accept(LabelProtocol.errorReply(null, LabelProtocol.CODE_INTERNAL, disabledReason));
      return;
    }

    LabelProtocol.ParseResult parsed =
        LabelProtocol.parse(
            message, queues.keySet(), loadResult.token(), loadResult.maxLabels());
    handleParsed(parsed, reply);
  }

  /**
   * Handles a pre-inspected {@link LabelProtocol.V1Envelope} without parsing JSON a second time,
   * invoking {@code reply} exactly once with a protocol v1 JSON reply.
   */
  public void handle(LabelProtocol.V1Envelope envelope, Consumer<String> reply) {
    if (reply == null) {
      throw new IllegalArgumentException("reply must not be null");
    }
    if (disabledReason != null) {
      onceReply(reply, null)
          .accept(LabelProtocol.errorReply(null, LabelProtocol.CODE_INTERNAL, disabledReason));
      return;
    }

    LabelProtocol.ParseResult parsed =
        LabelProtocol.parse(
            envelope, queues.keySet(), loadResult.token(), loadResult.maxLabels());
    handleParsed(parsed, reply);
  }

  private void handleParsed(LabelProtocol.ParseResult parsed, Consumer<String> reply) {
    if (!parsed.isOk()) {
      logger.warn(
          "Rejected label request jobId={} code={}: {}",
          LabelProtocol.sanitizeForLog(parsed.getErrorJobId()),
          parsed.getErrorCode(),
          LabelProtocol.sanitizeForLog(parsed.getErrorMessage()));
      onceReply(reply, parsed.getErrorJobId()).accept(parsed.toErrorReplyJson());
      return;
    }

    final LabelJob job = parsed.getJob();
    final String jobId = job.getJobId();
    final Consumer<String> singleReply = onceReply(reply, jobId);

    if (shutdown.get()) {
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId, LabelProtocol.CODE_INTERNAL, "Label service is shutting down"));
      return;
    }

    JobRegistry.Registration reg = registry.acquire(jobId, singleReply);
    if (reg.isCached()) {
      String cached = reg.cachedReply().get();
      logger.info(
          "Duplicate label request jobId={} returning cached reply",
          LabelProtocol.sanitizeForLog(jobId));
      singleReply.accept(cached);
      return;
    }
    if (reg.isInFlight()) {
      logger.info(
          "Duplicate label request jobId={} attached to in-flight job",
          LabelProtocol.sanitizeForLog(jobId));
      return;
    }

    LabelJobQueue queue = queues.get(job.getPrinterId());
    if (queue == null) {
      String err =
          LabelProtocol.errorReply(
              jobId,
              LabelProtocol.CODE_UNKNOWN_PRINTER,
              "unknown printer '" + job.getPrinterId() + "'");
      registry.releaseInFlight(jobId, err);
      singleReply.accept(err);
      return;
    }

    Consumer<JobOutcome> onOutcome =
        new Consumer<JobOutcome>() {
          @Override
          public void accept(JobOutcome outcome) {
            String replyJson = toReplyJson(jobId, outcome);
            registry.remember(jobId, replyJson);
            singleReply.accept(replyJson);
          }
        };

    QueuedJob queuedJob =
        (job.getType() == LabelJob.Type.CALIBRATE)
            ? QueuedJob.calibrate(jobId, onOutcome)
            : QueuedJob.label(jobId, job.getLabels(), onOutcome);

    boolean accepted;
    try {
      accepted = queue.submit(queuedJob);
    } catch (Throwable t) {
      logger.error(
          "Unexpected error submitting jobId={} to printer={}",
          LabelProtocol.sanitizeForLog(jobId),
          LabelProtocol.sanitizeForLog(job.getPrinterId()),
          t);
      String err =
          LabelProtocol.errorReply(
              jobId, LabelProtocol.CODE_INTERNAL, "Failed to enqueue label job");
      registry.releaseInFlight(jobId, err);
      singleReply.accept(err);
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      return;
    }

    if (!accepted) {
      String err;
      if (shutdown.get() || queue.isShutdown()) {
        logger.warn(
            "Rejected label request jobId={} printer={}: service shutting down",
            LabelProtocol.sanitizeForLog(jobId),
            LabelProtocol.sanitizeForLog(job.getPrinterId()));
        err =
            LabelProtocol.errorReply(
                jobId, LabelProtocol.CODE_INTERNAL, "Label service is shutting down");
      } else {
        logger.warn(
            "Rejected label request jobId={} printer={} code={}",
            LabelProtocol.sanitizeForLog(jobId),
            LabelProtocol.sanitizeForLog(job.getPrinterId()),
            LabelProtocol.CODE_QUEUE_FULL);
        err =
            LabelProtocol.errorReply(
                jobId,
                LabelProtocol.CODE_QUEUE_FULL,
                "Print queue for printer '" + job.getPrinterId() + "' is full");
      }
      registry.releaseInFlight(jobId, err);
      singleReply.accept(err);
    }
  }

  /**
   * Submits a calibration job for {@code profileId} directly through the profile's queue,
   * bypassing {@code label.token} for local GUI use (P8). Invokes {@code reply} exactly once with
   * a protocol v1 JSON reply.
   */
  public void calibrate(String profileId, Consumer<String> reply) {
    if (reply == null) {
      throw new IllegalArgumentException("reply must not be null");
    }

    final String jobId = "gui-calibrate-" + UUID.randomUUID().toString();
    final Consumer<String> singleReply = onceReply(reply, jobId);

    if (disabledReason != null) {
      singleReply.accept(
          LabelProtocol.errorReply(jobId, LabelProtocol.CODE_INTERNAL, disabledReason));
      return;
    }

    if (profileId == null || profileId.trim().isEmpty()) {
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId, LabelProtocol.CODE_BAD_REQUEST, "printer must be a non-empty string"));
      return;
    }

    String trimmedId = profileId.trim();
    if (trimmedId.length() > LabelProtocol.MAX_PRINTER_ID_LENGTH
        || LabelProtocol.containsControlChar(trimmedId)) {
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId,
              LabelProtocol.CODE_BAD_REQUEST,
              "printer must be a printable string of 1 to "
                  + LabelProtocol.MAX_PRINTER_ID_LENGTH
                  + " chars"));
      return;
    }
    LabelJobQueue queue = queues.get(trimmedId);
    if (queue == null) {
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId,
              LabelProtocol.CODE_UNKNOWN_PRINTER,
              "unknown printer '" + trimmedId + "'"));
      return;
    }

    if (shutdown.get() || queue.isShutdown()) {
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId, LabelProtocol.CODE_INTERNAL, "Label service is shutting down"));
      return;
    }

    QueuedJob queuedJob =
        QueuedJob.calibrate(
            jobId,
            new Consumer<JobOutcome>() {
              @Override
              public void accept(JobOutcome outcome) {
                singleReply.accept(toReplyJson(jobId, outcome));
              }
            });

    boolean accepted;
    try {
      accepted = queue.submit(queuedJob);
    } catch (Throwable t) {
      logger.error(
          "Unexpected error submitting calibration job for printer={}",
          LabelProtocol.sanitizeForLog(trimmedId),
          t);
      singleReply.accept(
          LabelProtocol.errorReply(
              jobId, LabelProtocol.CODE_INTERNAL, "Failed to enqueue calibration job"));
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      return;
    }

    if (!accepted) {
      if (shutdown.get() || queue.isShutdown()) {
        singleReply.accept(
            LabelProtocol.errorReply(
                jobId, LabelProtocol.CODE_INTERNAL, "Label service is shutting down"));
      } else {
        logger.warn(
            "Rejected GUI calibration jobId={} printer={} code={}",
            jobId,
            trimmedId,
            LabelProtocol.CODE_QUEUE_FULL);
        singleReply.accept(
            LabelProtocol.errorReply(
                jobId,
                LabelProtocol.CODE_QUEUE_FULL,
                "Print queue for printer '" + trimmedId + "' is full"));
      }
    }
  }

  /** Returns {@code true} if this service is disabled due to a startup failure. */
  public boolean isDisabled() {
    return disabledReason != null;
  }

  /** Returns the configured valid printer profile IDs in declaration order. */
  public Set<String> profileIds() {
    return Collections.unmodifiableSet(queues.keySet());
  }

  /** Returns the loaded profile metadata (token value is never exposed in {@code toString()}). */
  public LabelPrinterProfile.LoadResult loadResult() {
    return loadResult;
  }

  /** Returns the injected clock. */
  public Clock clock() {
    return clock;
  }

  /** Stops all configured printer queues. Idempotent. */
  public void shutdown() {
    if (!shutdown.compareAndSet(false, true)) {
      return;
    }
    for (LabelJobQueue queue : queues.values()) {
      queue.shutdown();
    }
  }

  @Override
  public void close() {
    shutdown();
  }

  public boolean isShutdown() {
    return shutdown.get();
  }

  /** Waits up to {@code timeout} for every queue consumer thread to terminate after shutdown. */
  public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
    if (unit == null) {
      throw new IllegalArgumentException("unit must not be null");
    }
    long deadlineNanos = System.nanoTime() + Math.max(0L, unit.toNanos(timeout));
    boolean allTerminated = true;
    for (LabelJobQueue queue : queues.values()) {
      long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
      if (!queue.awaitTermination(remainingNanos, TimeUnit.NANOSECONDS)) {
        allTerminated = false;
      }
    }
    return allTerminated;
  }

  @Override
  public String toString() {
    return "LabelService{"
        + "profiles=" + queues.keySet()
        + ", tokenConfigured=" + loadResult.hasToken()
        + ", shutdown=" + shutdown.get()
        + '}';
  }

  private static String toReplyJson(String jobId, JobOutcome outcome) {
    if (outcome == null) {
      return LabelProtocol.errorReply(
          jobId, LabelProtocol.CODE_INTERNAL, "Missing print job outcome");
    }
    if (outcome.isOk()) {
      return LabelProtocol.okReply(jobId, outcome.rows(), outcome.labels(), outcome.ms());
    }
    return LabelProtocol.errorReply(jobId, outcome.code(), outcome.message());
  }

  private static Consumer<String> onceReply(final Consumer<String> delegate, final String jobId) {
    final AtomicBoolean sent = new AtomicBoolean(false);
    return new Consumer<String>() {
      @Override
      public void accept(String replyJson) {
        if (!sent.compareAndSet(false, true)) {
          logger.warn(
              "Suppressing duplicate reply delivery for jobId={}",
              LabelProtocol.sanitizeForLog(jobId));
          return;
        }
        try {
          delegate.accept(replyJson);
        } catch (Throwable t) {
          logger.warn(
              "Reply callback failed for jobId={}: {}",
              LabelProtocol.sanitizeForLog(jobId),
              t.getMessage());
          if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
          }
        }
      }
    };
  }

  private static Clock requireClock(Clock clock) {
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    return clock;
  }
}
