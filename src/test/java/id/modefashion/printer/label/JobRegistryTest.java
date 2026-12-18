package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Test;

public class JobRegistryTest {

  private static final class MutableClock extends Clock {
    private final AtomicLong millis;

    MutableClock(long initialMillis) {
      this.millis = new AtomicLong(initialMillis);
    }

    void advance(Duration duration) {
      millis.addAndGet(duration.toMillis());
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis.get());
    }

    @Override
    public long millis() {
      return millis.get();
    }
  }

  @Test
  public void repeatWithinTenMinutesReturnsCachedAndAfterTenMinutesIsNew() {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    JobRegistry registry = new JobRegistry(clock);
    String reply = LabelProtocol.okReply("job-1", 1, 2, 120);

    assertFalse(registry.cachedReply("job-1").isPresent());
    registry.remember("job-1", reply);

    // Immediately cached.
    assertEquals(Optional.of(reply), registry.cachedReply("job-1"));

    // Still cached at 9 min 59.999 s.
    clock.advance(Duration.ofMinutes(10).minusMillis(1));
    assertEquals(Optional.of(reply), registry.cachedReply("job-1"));
    JobRegistry.Registration regBeforeExpiry = registry.acquire("job-1", null);
    assertTrue(regBeforeExpiry.isCached());
    assertEquals(Optional.of(reply), regBeforeExpiry.cachedReply());

    // Expired at exactly 10 min -> treated as new job.
    clock.advance(Duration.ofMillis(1));
    assertFalse(registry.cachedReply("job-1").isPresent());
    assertEquals(0, registry.cachedCount());

    JobRegistry.Registration regAfterExpiry = registry.acquire("job-1", null);
    assertTrue(regAfterExpiry.isAcquired());
    assertEquals(1, registry.inFlightCount());
  }

  @Test
  public void prunesExpiredEntriesAndBoundsMemory() {
    MutableClock clock = new MutableClock(1_000_000L);
    JobRegistry registry = new JobRegistry(clock, JobRegistry.DEFAULT_TTL_MILLIS, 3);

    registry.remember("j1", "r1");
    clock.advance(Duration.ofMinutes(2));
    registry.remember("j2", "r2");
    clock.advance(Duration.ofMinutes(2));
    registry.remember("j3", "r3");
    assertEquals(3, registry.cachedCount());

    // 4th entry evicts oldest (j1) because maxEntries = 3.
    registry.remember("j4", "r4");
    assertEquals(3, registry.cachedCount());
    assertFalse(registry.cachedReply("j1").isPresent());
    assertTrue(registry.cachedReply("j2").isPresent());
    assertTrue(registry.cachedReply("j3").isPresent());
    assertTrue(registry.cachedReply("j4").isPresent());

    // Advance 8 minutes: j2 (age 10m) expires, j3 (age 8m) and j4 (age 8m) remain.
    clock.advance(Duration.ofMinutes(8));
    assertFalse(registry.cachedReply("j2").isPresent());
    assertEquals(2, registry.cachedCount());
  }

  @Test
  public void inFlightDuplicateReceivesReplyWhenFirstFinishes() {
    MutableClock clock = new MutableClock(5_000_000L);
    JobRegistry registry = new JobRegistry(clock);

    // First arrival acquires execution.
    JobRegistry.Registration first = registry.acquire("dup-1", null);
    assertTrue(first.isAcquired());
    assertFalse(registry.registerInFlight("dup-1"));

    // Duplicate arrives while in-flight and attaches callback.
    AtomicReference<String> dupReply = new AtomicReference<String>();
    JobRegistry.Registration second =
        registry.acquire(
            "dup-1",
            new Consumer<String>() {
              @Override
              public void accept(String reply) {
                dupReply.set(reply);
              }
            });
    assertTrue(second.isInFlight());
    assertFalse(second.cachedReply().isPresent());
    assertEquals(null, dupReply.get());

    // First completes -> duplicate callback receives exact reply, and subsequent arrives get cached.
    String finalReply = LabelProtocol.okReply("dup-1", 2, 3, 450);
    registry.remember("dup-1", finalReply);

    assertEquals(finalReply, dupReply.get());
    assertEquals(0, registry.inFlightCount());
    assertEquals(1, registry.cachedCount());

    JobRegistry.Registration third = registry.acquire("dup-1", null);
    assertTrue(third.isCached());
    assertEquals(Optional.of(finalReply), third.cachedReply());
  }

  @Test
  public void releaseInFlightNotifiesWaitersWithoutCaching() {
    MutableClock clock = new MutableClock(5_000_000L);
    JobRegistry registry = new JobRegistry(clock);

    assertTrue(registry.acquire("qfull-1", null).isAcquired());

    AtomicReference<String> waiterReply = new AtomicReference<String>();
    assertTrue(
        registry
            .acquire(
                "qfull-1",
                new Consumer<String>() {
                  @Override
                  public void accept(String reply) {
                    waiterReply.set(reply);
                  }
                })
            .isInFlight());

    String err = LabelProtocol.errorReply("qfull-1", LabelProtocol.CODE_QUEUE_FULL, "queue full");
    registry.releaseInFlight("qfull-1", err);

    assertEquals(err, waiterReply.get());
    assertFalse(registry.cachedReply("qfull-1").isPresent());
    assertEquals(0, registry.inFlightCount());

    // Retry with same jobId can acquire fresh.
    assertTrue(registry.acquire("qfull-1", null).isAcquired());
  }

  @Test
  public void failingDuplicateCallbackDoesNotBlockOtherWaiters() {
    MutableClock clock = new MutableClock(5_000_000L);
    JobRegistry registry = new JobRegistry(clock);

    assertTrue(registry.acquire("job-err-cb", null).isAcquired());

    registry.acquire(
        "job-err-cb",
        new Consumer<String>() {
          @Override
          public void accept(String reply) {
            throw new RuntimeException("simulated broken websocket");
          }
        });

    AtomicReference<String> healthyReply = new AtomicReference<String>();
    registry.acquire(
        "job-err-cb",
        new Consumer<String>() {
          @Override
          public void accept(String reply) {
            healthyReply.set(reply);
          }
        });

    String reply = LabelProtocol.okReply("job-err-cb", 1, 1, 50);
    registry.remember("job-err-cb", reply);

    assertEquals(reply, healthyReply.get());
  }

  @Test
  public void concurrentDuplicatesCoalesceToSingleExecutionAndAllReceiveReply() throws Exception {
    MutableClock clock = new MutableClock(10_000_000L);
    final JobRegistry registry = new JobRegistry(clock);
    final int threadCount = 12;
    final String jobId = "concurrent-job-1";
    final String expectedReply = LabelProtocol.okReply(jobId, 2, 4, 333);

    ExecutorService pool = Executors.newFixedThreadPool(threadCount);
    final CountDownLatch allReady = new CountDownLatch(threadCount);
    final CountDownLatch startGate = new CountDownLatch(1);
    final CountDownLatch winnerAcquired = new CountDownLatch(1);
    final CountDownLatch allowWinnerToFinish = new CountDownLatch(1);
    final CountDownLatch allRepliesReceived = new CountDownLatch(threadCount);

    final AtomicInteger acquiredCount = new AtomicInteger(0);
    final AtomicInteger nonWinnerCount = new AtomicInteger(0);
    final List<String> receivedReplies = new CopyOnWriteArrayList<String>();

    try {
      for (int i = 0; i < threadCount; i++) {
        pool.submit(
            new Runnable() {
              @Override
              public void run() {
                allReady.countDown();
                try {
                  startGate.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                  return;
                }

                Consumer<String> onReply =
                    new Consumer<String>() {
                      @Override
                      public void accept(String reply) {
                        receivedReplies.add(reply);
                        allRepliesReceived.countDown();
                      }
                    };

                JobRegistry.Registration reg = registry.acquire(jobId, onReply);
                if (reg.isAcquired()) {
                  acquiredCount.incrementAndGet();
                  winnerAcquired.countDown();
                  try {
                    allowWinnerToFinish.await(5, TimeUnit.SECONDS);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                  }
                  registry.remember(jobId, expectedReply);
                  onReply.accept(expectedReply);
                } else {
                  nonWinnerCount.incrementAndGet();
                  if (reg.isCached()) {
                    onReply.accept(reg.cachedReply().get());
                  }
                  // If IN_FLIGHT, onReply will be invoked by remember().
                }
              }
            });
      }

      assertTrue("all threads ready", allReady.await(5, TimeUnit.SECONDS));
      startGate.countDown();
      assertTrue("winner acquired", winnerAcquired.await(5, TimeUnit.SECONDS));

      // Let the winner complete and release all waiting duplicates.
      allowWinnerToFinish.countDown();
      assertTrue("all replies received", allRepliesReceived.await(5, TimeUnit.SECONDS));

      assertEquals(1, acquiredCount.get());
      assertEquals(threadCount - 1, nonWinnerCount.get());
      assertEquals(threadCount, receivedReplies.size());
      assertEquals(Collections.nCopies(threadCount, expectedReply), new ArrayList<String>(receivedReplies));
      assertEquals(0, registry.inFlightCount());
      assertEquals(1, registry.cachedCount());
    } finally {
      pool.shutdownNow();
    }
  }
}
