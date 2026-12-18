package id.modefashion.printer.label;

import java.util.Arrays;

/**
 * Retry budget and backoff schedule for transient {@code PRINTER_UNAVAILABLE} transport failures
 * when printing a label job.
 *
 * <p>Uses an injectable {@link Sleeper} so unit tests can assert backoff durations without real
 * wall-clock sleeping.
 */
public final class RetryPolicy {
  public static final int DEFAULT_MAX_RETRIES = 2;
  private static final long[] DEFAULT_BACKOFF_MILLIS = new long[] {500L, 1500L};

  /** Abstraction over {@link Thread#sleep(long)} so tests can record delays without waiting. */
  @FunctionalInterface
  public interface Sleeper {
    void sleep(long millis) throws InterruptedException;
  }

  private static final Sleeper THREAD_SLEEPER =
      new Sleeper() {
        @Override
        public void sleep(long millis) throws InterruptedException {
          Thread.sleep(millis);
        }
      };

  private final int maxRetries;
  private final long[] backoffMillis;
  private final Sleeper sleeper;

  /**
   * Creates a retry policy using {@link Thread#sleep(long)} for backoff pauses.
   *
   * @param maxRetries    number of retries after the initial attempt (must be &gt;= 0)
   * @param backoffMillis per-retry backoff durations in milliseconds; when shorter than
   *                      {@code maxRetries}, the last entry is reused for subsequent retries
   */
  public RetryPolicy(int maxRetries, long... backoffMillis) {
    this(maxRetries, backoffMillis, THREAD_SLEEPER);
  }

  /**
   * Creates a retry policy with a custom {@link Sleeper}.
   *
   * @param maxRetries    number of retries after the initial attempt (must be &gt;= 0)
   * @param backoffMillis per-retry backoff durations in milliseconds; may be empty for zero delay
   * @param sleeper       sleeper invoked between attempts (must not be {@code null})
   */
  public RetryPolicy(int maxRetries, long[] backoffMillis, Sleeper sleeper) {
    if (maxRetries < 0) {
      throw new IllegalArgumentException("maxRetries must be >= 0, got " + maxRetries);
    }
    if (sleeper == null) {
      throw new IllegalArgumentException("sleeper must not be null");
    }
    if (backoffMillis == null) {
      if (maxRetries > 0) {
        throw new IllegalArgumentException("backoffMillis must not be null when maxRetries > 0");
      }
      this.backoffMillis = new long[0];
    } else {
      long[] copy = Arrays.copyOf(backoffMillis, backoffMillis.length);
      for (int i = 0; i < copy.length; i++) {
        if (copy[i] < 0L) {
          throw new IllegalArgumentException(
              "backoffMillis[" + i + "] must be >= 0, got " + copy[i]);
        }
      }
      this.backoffMillis = copy;
    }
    this.maxRetries = maxRetries;
    this.sleeper = sleeper;
  }

  /** Returns the default policy: 2 retries (3 total attempts) with 500 ms and 1500 ms backoff. */
  public static RetryPolicy defaults() {
    return new RetryPolicy(DEFAULT_MAX_RETRIES, DEFAULT_BACKOFF_MILLIS, THREAD_SLEEPER);
  }

  /** Returns the default retry budget and backoffs using a custom {@link Sleeper}. */
  public static RetryPolicy defaults(Sleeper sleeper) {
    return new RetryPolicy(DEFAULT_MAX_RETRIES, DEFAULT_BACKOFF_MILLIS, sleeper);
  }

  /** Returns a policy that makes a single attempt with no retries. */
  public static RetryPolicy noRetry() {
    return new RetryPolicy(0, new long[0], THREAD_SLEEPER);
  }

  /** Number of retries allowed after the initial attempt. */
  public int maxRetries() {
    return maxRetries;
  }

  /** Total number of attempts (initial attempt + retries). */
  public int maxAttempts() {
    return 1 + maxRetries;
  }

  /**
   * Returns the backoff delay in milliseconds before the given 0-based retry index (0 = before the
   * first retry, 1 = before the second retry, etc.).
   */
  public long backoffMillisForRetry(int retryIndex) {
    if (retryIndex < 0) {
      throw new IllegalArgumentException("retryIndex must be >= 0, got " + retryIndex);
    }
    if (backoffMillis.length == 0) {
      return 0L;
    }
    return backoffMillis[Math.min(retryIndex, backoffMillis.length - 1)];
  }

  /** Sleeps for the backoff duration corresponding to the 0-based {@code retryIndex}. */
  public void sleepBeforeRetry(int retryIndex) throws InterruptedException {
    sleeper.sleep(backoffMillisForRetry(retryIndex));
  }
}
