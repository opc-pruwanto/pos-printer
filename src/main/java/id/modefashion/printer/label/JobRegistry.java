package id.modefashion.printer.label;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Thread-safe {@code jobId} idempotency registry for protocol v1 requests (spec §4.1).
 *
 * <p>Completed replies are cached for {@link #DEFAULT_TTL_MILLIS} (10 minutes) using an injected
 * {@link Clock} and pruned on every call to keep memory bounded. In-flight {@code jobId}s are also
 * tracked so duplicate requests arriving while the first is still queued or printing receive the
 * first request's reply when it finishes rather than printing twice.
 *
 * <h3>Intended usage in {@code PrintServer} (P7)</h3>
 * <pre>{@code
 * JobRegistry.Registration reg = registry.acquire(job.getJobId(), replySender);
 * if (reg.isCached()) {
 *   replySender.accept(reg.cachedReply().get());
 *   return;
 * }
 * if (reg.isInFlight()) {
 *   // replySender is already attached and will be called when the first job finishes.
 *   return;
 * }
 * // reg.isAcquired() -> submit to LabelJobQueue; on completion:
 * //   registry.remember(job.getJobId(), replyJson);
 * //   replySender.accept(replyJson);
 * // If the job is rejected before execution and should NOT be cached (e.g. QUEUE_FULL):
 * //   registry.releaseInFlight(job.getJobId(), replyJson);
 * //   replySender.accept(replyJson);
 * }</pre>
 */
public final class JobRegistry {
  private static final Logger logger = LoggerFactory.getLogger(JobRegistry.class);

  public static final long DEFAULT_TTL_MILLIS = 10L * 60L * 1000L;
  public static final int DEFAULT_MAX_ENTRIES = 10_000;

  private final Clock clock;
  private final long ttlMillis;
  private final int maxEntries;

  // Guarded by 'this'.
  private final LinkedHashMap<String, CacheEntry> completed =
      new LinkedHashMap<String, CacheEntry>();
  private final Map<String, List<Consumer<String>>> inFlight =
      new LinkedHashMap<String, List<Consumer<String>>>();

  public JobRegistry() {
    this(Clock.systemUTC(), DEFAULT_TTL_MILLIS, DEFAULT_MAX_ENTRIES);
  }

  public JobRegistry(Clock clock) {
    this(clock, DEFAULT_TTL_MILLIS, DEFAULT_MAX_ENTRIES);
  }

  public JobRegistry(Clock clock, long ttlMillis) {
    this(clock, ttlMillis, DEFAULT_MAX_ENTRIES);
  }

  public JobRegistry(Clock clock, long ttlMillis, int maxEntries) {
    if (clock == null) {
      throw new IllegalArgumentException("clock must not be null");
    }
    if (ttlMillis <= 0L) {
      throw new IllegalArgumentException("ttlMillis must be > 0, got " + ttlMillis);
    }
    if (maxEntries <= 0) {
      throw new IllegalArgumentException("maxEntries must be > 0, got " + maxEntries);
    }
    this.clock = clock;
    this.ttlMillis = ttlMillis;
    this.maxEntries = maxEntries;
  }

  /**
   * Returns the cached reply JSON for {@code jobId} if it completed within the TTL window.
   */
  public synchronized Optional<String> cachedReply(String jobId) {
    requireJobId(jobId);
    pruneExpiredLocked(clock.millis());
    CacheEntry entry = completed.get(jobId);
    return entry == null ? Optional.<String>empty() : Optional.of(entry.replyJson);
  }

  /**
   * Atomically checks cache and in-flight state for {@code jobId}:
   *
   * <ul>
   *   <li>If {@code jobId} has a non-expired cached reply, returns {@link Registration.Status#CACHED}
   *       containing that reply. {@code duplicateReplyCallback} is <em>not</em> invoked.
   *   <li>If {@code jobId} is currently in-flight, attaches {@code duplicateReplyCallback} (when
   *       non-null) so it will be invoked when {@link #remember} or {@link #releaseInFlight} is
   *       called, and returns {@link Registration.Status#IN_FLIGHT}.
   *   <li>Otherwise marks {@code jobId} as in-flight and returns {@link Registration.Status#ACQUIRED};
   *       the caller now owns execution and must eventually call {@link #remember} or
   *       {@link #releaseInFlight}.
   * </ul>
   */
  public synchronized Registration acquire(String jobId, Consumer<String> duplicateReplyCallback) {
    requireJobId(jobId);
    pruneExpiredLocked(clock.millis());

    CacheEntry cached = completed.get(jobId);
    if (cached != null) {
      return Registration.cached(cached.replyJson);
    }

    List<Consumer<String>> waiters = inFlight.get(jobId);
    if (waiters != null) {
      if (duplicateReplyCallback != null) {
        waiters.add(duplicateReplyCallback);
      }
      return Registration.inFlight();
    }

    inFlight.put(jobId, new ArrayList<Consumer<String>>());
    return Registration.acquired();
  }

  /**
   * Registers {@code jobId} as in-flight if it is neither cached nor already in-flight.
   *
   * @return {@code true} if newly registered as in-flight; {@code false} if already cached or
   *         in-flight
   */
  public boolean registerInFlight(String jobId) {
    return acquire(jobId, null).isAcquired();
  }

  /**
   * Records the final {@code replyJson} for {@code jobId} (expiring after the configured TTL),
   * clears any in-flight state for {@code jobId}, and delivers {@code replyJson} to any attached
   * duplicate callbacks outside the registry lock.
   */
  public void remember(String jobId, String replyJson) {
    requireJobId(jobId);
    if (replyJson == null) {
      throw new IllegalArgumentException("replyJson must not be null");
    }

    List<Consumer<String>> waiters;
    synchronized (this) {
      long now = clock.millis();
      pruneExpiredLocked(now);
      // Remove before put so updated entries move to the tail for oldest-first eviction.
      completed.remove(jobId);
      completed.put(jobId, new CacheEntry(replyJson, now));
      enforceMaxEntriesLocked();
      waiters = inFlight.remove(jobId);
    }

    notifyWaiters(jobId, replyJson, waiters);
  }

  /**
   * Clears in-flight state for {@code jobId} without caching a reply. If {@code replyJson} is
   * non-null, delivers it to any duplicate callbacks that attached while {@code jobId} was
   * in-flight (outside the registry lock).
   */
  public void releaseInFlight(String jobId, String replyJson) {
    requireJobId(jobId);
    List<Consumer<String>> waiters;
    synchronized (this) {
      pruneExpiredLocked(clock.millis());
      waiters = inFlight.remove(jobId);
    }
    if (replyJson != null) {
      notifyWaiters(jobId, replyJson, waiters);
    }
  }

  /** Returns the current number of non-expired cached replies (after pruning). */
  public synchronized int cachedCount() {
    pruneExpiredLocked(clock.millis());
    return completed.size();
  }

  /** Returns the current number of in-flight jobIds. */
  public synchronized int inFlightCount() {
    pruneExpiredLocked(clock.millis());
    return inFlight.size();
  }

  private void pruneExpiredLocked(long nowMillis) {
    if (completed.isEmpty()) {
      return;
    }
    Iterator<Map.Entry<String, CacheEntry>> it = completed.entrySet().iterator();
    while (it.hasNext()) {
      CacheEntry entry = it.next().getValue();
      if (nowMillis - entry.recordedAtMillis >= ttlMillis) {
        it.remove();
      }
    }
  }

  private void enforceMaxEntriesLocked() {
    while (completed.size() > maxEntries) {
      Iterator<Map.Entry<String, CacheEntry>> it = completed.entrySet().iterator();
      if (!it.hasNext()) {
        break;
      }
      it.next();
      it.remove();
    }
  }

  private static void notifyWaiters(
      String jobId, String replyJson, List<Consumer<String>> waiters) {
    if (waiters == null || waiters.isEmpty()) {
      return;
    }
    for (Consumer<String> waiter : waiters) {
      try {
        waiter.accept(replyJson);
      } catch (RuntimeException e) {
        logger.warn("Duplicate reply callback failed for jobId={}: {}", jobId, e.getMessage());
      }
    }
  }

  private static void requireJobId(String jobId) {
    if (jobId == null || jobId.isEmpty()) {
      throw new IllegalArgumentException("jobId must not be null or empty");
    }
  }

  private static final class CacheEntry {
    final String replyJson;
    final long recordedAtMillis;

    CacheEntry(String replyJson, long recordedAtMillis) {
      this.replyJson = replyJson;
      this.recordedAtMillis = recordedAtMillis;
    }
  }

  /** Outcome of {@link JobRegistry#acquire(String, Consumer)}. */
  public static final class Registration {
    public enum Status {
      /** Caller owns execution and must call {@link #remember} or {@link #releaseInFlight}. */
      ACQUIRED,
      /** Another request with the same {@code jobId} is in-flight; callback has been attached. */
      IN_FLIGHT,
      /** A non-expired reply is already cached and available via {@link #cachedReply()}. */
      CACHED
    }

    private static final Registration ACQUIRED_INSTANCE = new Registration(Status.ACQUIRED, null);
    private static final Registration IN_FLIGHT_INSTANCE = new Registration(Status.IN_FLIGHT, null);

    private final Status status;
    private final String cachedReply;

    private Registration(Status status, String cachedReply) {
      this.status = status;
      this.cachedReply = cachedReply;
    }

    static Registration acquired() {
      return ACQUIRED_INSTANCE;
    }

    static Registration inFlight() {
      return IN_FLIGHT_INSTANCE;
    }

    static Registration cached(String replyJson) {
      return new Registration(Status.CACHED, replyJson);
    }

    public Status status() {
      return status;
    }

    public boolean isAcquired() {
      return status == Status.ACQUIRED;
    }

    public boolean isInFlight() {
      return status == Status.IN_FLIGHT;
    }

    public boolean isCached() {
      return status == Status.CACHED;
    }

    public Optional<String> cachedReply() {
      return cachedReply == null ? Optional.<String>empty() : Optional.of(cachedReply);
    }
  }
}
