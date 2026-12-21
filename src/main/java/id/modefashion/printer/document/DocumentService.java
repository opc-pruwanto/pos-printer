package id.modefashion.printer.document;

import id.modefashion.printer.label.JobOutcome;
import id.modefashion.printer.label.JobRegistry;
import id.modefashion.printer.label.LabelProtocol;
import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import org.apache.commons.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Coordinates protocol v1 {@code type: "document"} jobs across configured 80 mm document queues
 * and the shared {@code jobId} idempotency registry.
 *
 * <p>Guarantees match {@code LabelService}: every {@link #handle(String, Consumer)} and
 * {@link #handle(LabelProtocol.V1Envelope, Consumer)} call invokes the reply callback exactly once;
 * tokens and document/customer text are never logged or included in {@link #toString()}; invalid
 * profiles and an empty shared token degrade to protocol errors without blocking server startup.
 */
public class DocumentService implements AutoCloseable {
  private static final Logger logger = LoggerFactory.getLogger(DocumentService.class);

  private static final Function<DocumentPrinterProfile, DocumentJobQueue> DEFAULT_QUEUE_FACTORY =
      new Function<DocumentPrinterProfile, DocumentJobQueue>() {
        @Override
        public DocumentJobQueue apply(DocumentPrinterProfile profile) {
          return new DocumentJobQueue(profile);
        }
      };

  private final DocumentPrinterProfile.LoadResult loadResult;
  private final Map<String, DocumentJobQueue> queues;
  private final JobRegistry registry;
  private final Clock clock;
  private final String disabledReason;
  private final AtomicBoolean shutdown = new AtomicBoolean(false);

  /** Loads {@code document.*}/{@code label.token} settings and creates a production service. */
  public static DocumentService fromConfig(Configuration config) {
    return new DocumentService(DocumentPrinterProfile.load(config));
  }

  /**
   * Loads document settings, returning a disabled service (and logging an ERROR) on any startup
   * failure so label/legacy receipt server startup is never blocked.
   */
  public static DocumentService fromConfigOrDisabled(Configuration config) {
    try {
      return fromConfig(config);
    } catch (Throwable t) {
      if (t instanceof VirtualMachineError) {
        throw (VirtualMachineError) t;
      }
      logger.error(
          "Failed to initialize DocumentService; document printing disabled while receipt server continues",
          t);
      return disabled("Document printing is disabled due to startup failure");
    }
  }

  /** Creates a disabled service with no printer queues that replies {@code INTERNAL} to requests. */
  public static DocumentService disabled(String reason) {
    String msg =
        (reason == null || reason.trim().isEmpty())
            ? "Document printing is disabled"
            : reason.trim();
    return new DocumentService(
        DocumentPrinterProfile.LoadResult.empty(),
        DEFAULT_QUEUE_FACTORY,
        new JobRegistry(Clock.systemUTC()),
        Clock.systemUTC(),
        msg);
  }

  /** Creates a production service with one {@link DocumentJobQueue} per valid profile. */
  public DocumentService(DocumentPrinterProfile.LoadResult loadResult) {
    this(
        loadResult,
        DEFAULT_QUEUE_FACTORY,
        new JobRegistry(Clock.systemUTC()),
        Clock.systemUTC(),
        null);
  }

  /** Creates a service with an injected queue factory and clock (creates a matching registry). */
  public DocumentService(
      DocumentPrinterProfile.LoadResult loadResult,
      Function<DocumentPrinterProfile, DocumentJobQueue> queueFactory,
      Clock clock) {
    this(loadResult, queueFactory, new JobRegistry(requireClock(clock)), clock, null);
  }

  /** Full constructor with injectable load result, queue factory, registry, and clock. */
  public DocumentService(
      DocumentPrinterProfile.LoadResult loadResult,
      Function<DocumentPrinterProfile, DocumentJobQueue> queueFactory,
      JobRegistry registry,
      Clock clock) {
    this(loadResult, queueFactory, registry, clock, null);
  }

  private DocumentService(
      DocumentPrinterProfile.LoadResult loadResult,
      Function<DocumentPrinterProfile, DocumentJobQueue> queueFactory,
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
      logger.warn("DocumentService initialized in disabled mode: {}", disabledReason);
      return;
    }

    for (DocumentPrinterProfile.InvalidProfile invalid : loadResult.invalidProfiles()) {
      logger.warn(
          "Document printer profile '{}' disabled: {}", invalid.profileId(), invalid.reason());
    }
    if (!loadResult.profiles().isEmpty() && !loadResult.hasToken()) {
      logger.warn("Document printing disabled until label.token is set");
    }

    Map<String, DocumentJobQueue> created = new LinkedHashMap<String, DocumentJobQueue>();
    try {
      for (Map.Entry<String, DocumentPrinterProfile> entry : loadResult.profiles().entrySet()) {
        DocumentJobQueue queue = queueFactory.apply(entry.getValue());
        if (queue == null) {
          throw new IllegalStateException(
              "queueFactory returned null for profile '" + entry.getKey() + "'");
        }
        created.put(entry.getKey(), queue);
      }
    } catch (Throwable t) {
      for (DocumentJobQueue queue : created.values()) {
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
      logger.info("DocumentService initialized with no document printer profiles");
    } else {
      logger.info(
          "DocumentService initialized with {} document printer profile(s): {}",
          this.queues.size(),
          this.queues.keySet());
    }
  }

  /**
   * Handles a protocol v1 document text frame and invokes {@code reply} exactly once with a
   * protocol v1 JSON reply.
   */
  public void handle(String message, Consumer<String> reply) {
    if (reply == null) {
      throw new IllegalArgumentException("reply must not be null");
    }
    if (disabledReason != null) {
      onceReply(reply, null)
          .accept(DocumentProtocol.errorReply(null, DocumentProtocol.CODE_INTERNAL, disabledReason));
      return;
    }
    DocumentProtocol.ParseResult parsed =
        DocumentProtocol.parse(
            message, queues.keySet(), loadResult.token(), loadResult.maxLines());
    handleParsed(parsed, reply);
  }

  /**
   * Handles a pre-inspected v1 envelope without reparsing JSON, invoking {@code reply} exactly once
   * with a protocol v1 JSON reply.
   */
  public void handle(LabelProtocol.V1Envelope envelope, Consumer<String> reply) {
    if (reply == null) {
      throw new IllegalArgumentException("reply must not be null");
    }
    if (disabledReason != null) {
      onceReply(reply, null)
          .accept(DocumentProtocol.errorReply(null, DocumentProtocol.CODE_INTERNAL, disabledReason));
      return;
    }
    DocumentProtocol.ParseResult parsed =
        DocumentProtocol.parse(
            envelope, queues.keySet(), loadResult.token(), loadResult.maxLines());
    handleParsed(parsed, reply);
  }

  private void handleParsed(DocumentProtocol.ParseResult parsed, Consumer<String> reply) {
    if (!parsed.isOk()) {
      logger.warn(
          "Rejected document request jobId={} code={}: {}",
          LabelProtocol.sanitizeForLog(parsed.getErrorJobId()),
          parsed.getErrorCode(),
          LabelProtocol.sanitizeForLog(parsed.getErrorMessage()));
      onceReply(reply, parsed.getErrorJobId()).accept(parsed.toErrorReplyJson());
      return;
    }

    final DocumentJob job = parsed.getJob();
    final String jobId = job.jobId();
    final Consumer<String> singleReply = onceReply(reply, jobId);

    if (shutdown.get()) {
      singleReply.accept(
          DocumentProtocol.errorReply(
              jobId, DocumentProtocol.CODE_INTERNAL, "Document service is shutting down"));
      return;
    }

    JobRegistry.Registration reg = registry.acquire(jobId, singleReply);
    if (reg.isCached()) {
      String cached = reg.cachedReply().get();
      logger.info(
          "Duplicate document request jobId={} returning cached reply",
          LabelProtocol.sanitizeForLog(jobId));
      singleReply.accept(cached);
      return;
    }
    if (reg.isInFlight()) {
      logger.info(
          "Duplicate document request jobId={} attached to in-flight job",
          LabelProtocol.sanitizeForLog(jobId));
      return;
    }

    DocumentJobQueue queue = queues.get(job.printerId());
    if (queue == null) {
      String err =
          DocumentProtocol.errorReply(
              jobId,
              DocumentProtocol.CODE_UNKNOWN_PRINTER,
              "unknown document printer '" + job.printerId() + "'");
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

    boolean accepted;
    try {
      accepted = queue.submit(job, onOutcome);
    } catch (Throwable t) {
      logger.error(
          "Unexpected error submitting document jobId={} to printer={}",
          LabelProtocol.sanitizeForLog(jobId),
          LabelProtocol.sanitizeForLog(job.printerId()),
          t);
      String err =
          DocumentProtocol.errorReply(
              jobId, DocumentProtocol.CODE_INTERNAL, "Failed to enqueue document job");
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
            "Rejected document request jobId={} printer={}: service shutting down",
            LabelProtocol.sanitizeForLog(jobId),
            LabelProtocol.sanitizeForLog(job.printerId()));
        err =
            DocumentProtocol.errorReply(
                jobId, DocumentProtocol.CODE_INTERNAL, "Document service is shutting down");
      } else {
        logger.warn(
            "Rejected document request jobId={} printer={} code={}",
            LabelProtocol.sanitizeForLog(jobId),
            LabelProtocol.sanitizeForLog(job.printerId()),
            DocumentProtocol.CODE_QUEUE_FULL);
        err =
            DocumentProtocol.errorReply(
                jobId,
                DocumentProtocol.CODE_QUEUE_FULL,
                "Print queue for printer '" + job.printerId() + "' is full");
      }
      registry.releaseInFlight(jobId, err);
      singleReply.accept(err);
    }
  }

  /** Returns {@code true} if this service is disabled due to a startup failure. */
  public boolean isDisabled() {
    return disabledReason != null;
  }

  /** Returns the configured valid document printer profile IDs in declaration order. */
  public Set<String> profileIds() {
    return Collections.unmodifiableSet(queues.keySet());
  }

  /** Returns the loaded profile metadata (token value is never exposed in {@code toString()}). */
  public DocumentPrinterProfile.LoadResult loadResult() {
    return loadResult;
  }

  /** Returns the injected clock. */
  public Clock clock() {
    return clock;
  }

  /** Stops all configured document queues. Idempotent. */
  public void shutdown() {
    if (!shutdown.compareAndSet(false, true)) {
      return;
    }
    for (DocumentJobQueue queue : queues.values()) {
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
    for (DocumentJobQueue queue : queues.values()) {
      long remainingNanos = Math.max(0L, deadlineNanos - System.nanoTime());
      if (!queue.awaitTermination(remainingNanos, TimeUnit.NANOSECONDS)) {
        allTerminated = false;
      }
    }
    return allTerminated;
  }

  @Override
  public String toString() {
    return "DocumentService{"
        + "profiles=" + queues.keySet()
        + ", tokenConfigured=" + loadResult.hasToken()
        + ", shutdown=" + shutdown.get()
        + '}';
  }

  private static String toReplyJson(String jobId, JobOutcome outcome) {
    if (outcome == null) {
      return DocumentProtocol.errorReply(
          jobId, DocumentProtocol.CODE_INTERNAL, "Missing print job outcome");
    }
    if (outcome.isOk()) {
      return DocumentProtocol.okReply(jobId, outcome.rows(), outcome.ms());
    }
    return DocumentProtocol.errorReply(jobId, outcome.code(), outcome.message());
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
