package id.modefashion.printer.label;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.print.PrintException;
import org.junit.After;
import org.junit.Test;

public class LabelJobQueueTest {

  private static final long TIMEOUT_SECONDS = 5L;

  private LabelJobQueue queue;

  @After
  public void tearDown() throws Exception {
    if (queue != null) {
      queue.shutdown();
      assertTrue(
          "consumer thread should terminate promptly after shutdown",
          queue.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }
  }

  private static LabelPrinterProfile profileWithCapacity(int capacity) {
    return new LabelPrinterProfile(
        "argox1",
        "ARGOX_RAW",
        LabelPrinterProfile.DEFAULT_LANGUAGE,
        LabelPrinterProfile.DEFAULT_DPI,
        LabelGeometry.defaults(),
        LabelPrinterProfile.DEFAULT_LIFT_MM,
        LabelPrinterProfile.DEFAULT_IMAGE_MODULE,
        capacity);
  }

  private static List<LabelData> labelsOf(String itemPrefix, int count) {
    List<LabelData> list = new ArrayList<LabelData>(count);
    for (int i = 1; i <= count; i++) {
      list.add(
          new LabelData(
              "BAR",
              "14:32",
              "Meja " + i,
              itemPrefix + " #" + i,
              i + "/" + count,
              "Guest " + i,
              "note " + i));
    }
    return list;
  }

  @Test
  public void twoConcurrentJobsWriteFullPayloadsWithoutInterleavingAndInSubmitOrder()
      throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(10);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    List<LabelData> jobALabels = labelsOf("KOPI SUSU", 3); // 2 rows
    List<LabelData> jobBLabels = labelsOf("MATCHA LATTE", 2); // 1 row
    byte[] expectedA = rowPrinter.labelBytes(jobALabels);
    byte[] expectedB = rowPrinter.labelBytes(jobBLabels);

    FakeTransport transport = new FakeTransport();
    AtomicLong clock = new AtomicLong(1000L);
    transport.onWriteHook =
        bytes -> clock.addAndGet(25L);

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.defaults(ms -> {}),
            clock::get);

    // 1) Submit two jobs concurrently from two threads racing at a CyclicBarrier.
    CyclicBarrier startTogether = new CyclicBarrier(2);
    CountDownLatch bothDone = new CountDownLatch(2);
    List<String> completionOrder = Collections.synchronizedList(new ArrayList<String>());
    AtomicReference<JobOutcome> outcomeA = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> outcomeB = new AtomicReference<JobOutcome>();
    AtomicBoolean submitAOk = new AtomicBoolean(false);
    AtomicBoolean submitBOk = new AtomicBoolean(false);
    AtomicReference<Throwable> threadError = new AtomicReference<Throwable>();

    Thread t1 =
        new Thread(
            () -> {
              try {
                startTogether.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean accepted =
                    queue.submit(
                        QueuedJob.label(
                            "job-A",
                            jobALabels,
                            outcome -> {
                              outcomeA.set(outcome);
                              completionOrder.add("job-A");
                              bothDone.countDown();
                            }));
                submitAOk.set(accepted);
              } catch (Throwable t) {
                threadError.compareAndSet(null, t);
              }
            });

    Thread t2 =
        new Thread(
            () -> {
              try {
                startTogether.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean accepted =
                    queue.submit(
                        QueuedJob.label(
                            "job-B",
                            jobBLabels,
                            outcome -> {
                              outcomeB.set(outcome);
                              completionOrder.add("job-B");
                              bothDone.countDown();
                            }));
                submitBOk.set(accepted);
              } catch (Throwable t) {
                threadError.compareAndSet(null, t);
              }
            });

    t1.start();
    t2.start();
    t1.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
    t2.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));

    assertNull("submitter thread threw", threadError.get());
    assertTrue(submitAOk.get());
    assertTrue(submitBOk.get());
    assertTrue(bothDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(2, transport.writes.size());
    assertEquals(1, transport.maxConcurrentWrites.get());
    assertTrue(outcomeA.get().isOk());
    assertEquals(2, outcomeA.get().rows());
    assertEquals(3, outcomeA.get().labels());
    assertEquals(25L, outcomeA.get().ms());

    assertTrue(outcomeB.get().isOk());
    assertEquals(1, outcomeB.get().rows());
    assertEquals(2, outcomeB.get().labels());
    assertEquals(25L, outcomeB.get().ms());

    // Each write matches the full LabelRowPrinter output of its job in the exact order processed.
    assertEquals(2, completionOrder.size());
    if ("job-A".equals(completionOrder.get(0))) {
      assertEquals("job-B", completionOrder.get(1));
      assertArrayEquals(expectedA, transport.writes.get(0));
      assertArrayEquals(expectedB, transport.writes.get(1));
    } else {
      assertEquals("job-B", completionOrder.get(0));
      assertEquals("job-A", completionOrder.get(1));
      assertArrayEquals(expectedB, transport.writes.get(0));
      assertArrayEquals(expectedA, transport.writes.get(1));
    }
  }

  @Test
  public void queuedJobsExecuteStrictlyInSubmitOrderWithFullBytes() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(10);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    List<LabelData> labels0 = labelsOf("BLOCKER", 1);
    List<LabelData> labels1 = labelsOf("FIRST", 3); // 2 rows
    List<LabelData> labels2 = labelsOf("SECOND", 1); // 1 row

    byte[] expected0 = rowPrinter.labelBytes(labels0);
    byte[] expected1 = rowPrinter.labelBytes(labels1);
    byte[] expected2 = rowPrinter.labelBytes(labels2);

    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    FakeTransport transport = new FakeTransport();
    transport.blockFirstWrite(firstWriteEntered, releaseFirstWrite);

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.defaults(ms -> {}),
            () -> 0L);

    List<String> callbackOrder = Collections.synchronizedList(new ArrayList<String>());
    CountDownLatch allDone = new CountDownLatch(3);

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "job-0",
                labels0,
                o -> {
                  callbackOrder.add("job-0");
                  allDone.countDown();
                })));
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // While job-0 is blocked in write(), submit job-1 then job-2 in known order.
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "job-1",
                labels1,
                o -> {
                  callbackOrder.add("job-1");
                  allDone.countDown();
                })));
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "job-2",
                labels2,
                o -> {
                  callbackOrder.add("job-2");
                  allDone.countDown();
                })));

    releaseFirstWrite.countDown();
    assertTrue(allDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(Arrays.asList("job-0", "job-1", "job-2"), callbackOrder);
    assertEquals(3, transport.writes.size());
    assertArrayEquals(expected0, transport.writes.get(0));
    assertArrayEquals(expected1, transport.writes.get(1));
    assertArrayEquals(expected2, transport.writes.get(2));
  }

  @Test
  public void submitReturnsFalseImmediatelyWhenCapacityReachedWhileConsumerBlocked()
      throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(2);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    FakeTransport transport = new FakeTransport();
    transport.blockFirstWrite(firstWriteEntered, releaseFirstWrite);

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.defaults(ms -> {}),
            () -> 0L);

    CountDownLatch acceptedDone = new CountDownLatch(3);
    AtomicInteger rejectedCallbackCount = new AtomicInteger(0);

    // Job 0 is immediately dequeued by consumer and blocks inside write().
    assertTrue(
        queue.submit(QueuedJob.label("j0", labelsOf("A", 1), o -> acceptedDone.countDown())));
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Queue capacity is 2: j1 and j2 fill the queue.
    assertTrue(
        queue.submit(QueuedJob.label("j1", labelsOf("B", 1), o -> acceptedDone.countDown())));
    assertTrue(
        queue.submit(QueuedJob.label("j2", labelsOf("C", 1), o -> acceptedDone.countDown())));
    assertEquals(2, queue.queueSize());

    // Queue is now full -> submit must return false immediately and never invoke its callback.
    assertFalse(
        queue.submit(
            QueuedJob.label("j3", labelsOf("D", 1), o -> rejectedCallbackCount.incrementAndGet())));

    releaseFirstWrite.countDown();
    assertTrue(acceptedDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(3, transport.writes.size());
    assertEquals(0, rejectedCallbackCount.get());
  }

  @Test
  public void retriesUnavailableTwiceThenSucceedsOnThirdWrite() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    List<LabelData> labels = labelsOf("ESPRESSO", 3);
    byte[] expectedBytes = rowPrinter.labelBytes(labels);

    FakeTransport transport = new FakeTransport();
    transport.scriptFailure(
        new PrintTransportException(
            PrintTransportException.Kind.QUEUE_NOT_FOUND,
            "Raw print queue not found: 'ARGOX_RAW'. Not falling back to another printer."));
    transport.scriptFailure(
        new PrintTransportException(
            PrintTransportException.Kind.UNAVAILABLE,
            "Failed writing to raw print queue 'ARGOX_RAW'",
            new PrintException("Printer could not start doc.")));
    // 3rd attempt succeeds.

    List<Long> recordedSleeps = Collections.synchronizedList(new ArrayList<Long>());
    AtomicLong clock = new AtomicLong(500L);
    RetryPolicy policy =
        RetryPolicy.defaults(
            ms -> {
              recordedSleeps.add(ms);
              clock.addAndGet(ms);
            });

    queue = new LabelJobQueue(profile, transport, rowPrinter, policy, clock::get);

    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<JobOutcome> result = new AtomicReference<JobOutcome>();
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "retry-ok",
                labels,
                outcome -> {
                  result.set(outcome);
                  done.countDown();
                })));

    assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(3, transport.writes.size());
    // Every retry wrote the exact same full pre-rendered byte array.
    assertArrayEquals(expectedBytes, transport.writes.get(0));
    assertArrayEquals(expectedBytes, transport.writes.get(1));
    assertArrayEquals(expectedBytes, transport.writes.get(2));
    assertEquals(Arrays.asList(500L, 1500L), recordedSleeps);

    JobOutcome outcome = result.get();
    assertNotNull(outcome);
    assertTrue(outcome.isOk());
    assertEquals(2, outcome.rows());
    assertEquals(3, outcome.labels());
    assertEquals(2000L, outcome.ms());
  }

  @Test
  public void unavailableThreeTimesReturnsPrinterUnavailable() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    FakeTransport transport = new FakeTransport();
    for (int i = 0; i < 3; i++) {
      transport.scriptFailure(
          new PrintTransportException(
              PrintTransportException.Kind.QUEUE_NOT_FOUND,
              "Raw print queue not found: 'ARGOX_RAW'. Not falling back to another printer."));
    }

    List<Long> recordedSleeps = Collections.synchronizedList(new ArrayList<Long>());
    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.defaults(recordedSleeps::add),
            () -> 100L);

    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<JobOutcome> result = new AtomicReference<JobOutcome>();
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "retry-exhausted",
                labelsOf("LATTE", 1),
                outcome -> {
                  result.set(outcome);
                  done.countDown();
                })));

    assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(3, transport.writes.size());
    assertEquals(Arrays.asList(500L, 1500L), recordedSleeps);

    JobOutcome outcome = result.get();
    assertNotNull(outcome);
    assertFalse(outcome.isOk());
    assertEquals(JobOutcome.CODE_PRINTER_UNAVAILABLE, outcome.code());
    assertTrue(outcome.message().contains("ARGOX_RAW"));
  }

  @Test
  public void nonUnavailableWriteFailureReturnsPrintFailedWithNoRetry() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    FakeTransport transport = new FakeTransport();
    transport.scriptFailure(
        new PrintTransportException(
            PrintTransportException.Kind.WRITE_FAILED,
            "Failed writing to raw print queue 'ARGOX_RAW'",
            new PrintException("I/O error writing to USB port")));

    List<Long> recordedSleeps = Collections.synchronizedList(new ArrayList<Long>());
    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.defaults(recordedSleeps::add),
            () -> 0L);

    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<JobOutcome> result = new AtomicReference<JobOutcome>();
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "write-fail",
                labelsOf("TEA", 1),
                outcome -> {
                  result.set(outcome);
                  done.countDown();
                })));

    assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, transport.writes.size());
    assertTrue("must not retry non-unavailable write failure", recordedSleeps.isEmpty());

    JobOutcome outcome = result.get();
    assertNotNull(outcome);
    assertFalse(outcome.isOk());
    assertEquals(JobOutcome.CODE_PRINT_FAILED, outcome.code());
    assertTrue(outcome.message().contains("I/O error writing to USB port"));
  }

  @Test
  public void callbackRunsExactlyOnceOnConsumerThreadAndOnlyAfterWriteReturns() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    List<String> events = Collections.synchronizedList(new ArrayList<String>());
    CountDownLatch writeEntered = new CountDownLatch(1);
    CountDownLatch releaseWrite = new CountDownLatch(1);
    FakeTransport transport = new FakeTransport();
    transport.onWriteHook =
        bytes -> {
          events.add("write-start");
          writeEntered.countDown();
          try {
            if (!releaseWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
              throw new RuntimeException("timed out waiting to release write");
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
          }
          events.add("write-end");
        };

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.noRetry(),
            () -> 0L);

    AtomicInteger callbackCount = new AtomicInteger(0);
    AtomicReference<String> callbackThreadName = new AtomicReference<String>();
    AtomicBoolean callbackThreadDaemon = new AtomicBoolean(false);
    CountDownLatch callbackDone = new CountDownLatch(1);

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "after-write",
                labelsOf("MOCHA", 1),
                outcome -> {
                  events.add("callback");
                  callbackThreadName.set(Thread.currentThread().getName());
                  callbackThreadDaemon.set(Thread.currentThread().isDaemon());
                  callbackCount.incrementAndGet();
                  callbackDone.countDown();
                })));

    assertTrue(writeEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    // While write() is blocked, callback must not have been invoked yet.
    assertEquals(0, callbackCount.get());
    assertEquals(Collections.singletonList("write-start"), new ArrayList<String>(events));

    releaseWrite.countDown();
    assertTrue(callbackDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(1, callbackCount.get());
    assertEquals(Arrays.asList("write-start", "write-end", "callback"), events);
    assertEquals("label-queue-argox1", callbackThreadName.get());
    assertTrue(callbackThreadDaemon.get());
  }

  @Test
  public void callbackExceptionDoesNotKillConsumerNextJobStillProcessed() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    FakeTransport transport = new FakeTransport();

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.noRetry(),
            () -> 0L);

    CountDownLatch firstCallbackInvoked = new CountDownLatch(1);
    CountDownLatch secondDone = new CountDownLatch(1);
    AtomicReference<JobOutcome> secondOutcome = new AtomicReference<JobOutcome>();

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "throwing-cb",
                labelsOf("FIRST", 1),
                outcome -> {
                  firstCallbackInvoked.countDown();
                  throw new IllegalStateException("boom from callback");
                })));

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "after-boom",
                labelsOf("SECOND", 2),
                outcome -> {
                  secondOutcome.set(outcome);
                  secondDone.countDown();
                })));

    assertTrue(firstCallbackInvoked.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(secondDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(2, transport.writes.size());
    assertNotNull(secondOutcome.get());
    assertTrue(secondOutcome.get().isOk());
    assertEquals(1, secondOutcome.get().rows());
    assertEquals(2, secondOutcome.get().labels());
  }

  @Test
  public void shutdownDeliversInternalOutcomeToAllQueuedJobsWithoutSilentDrop() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    FakeTransport transport = new FakeTransport();
    transport.blockFirstWrite(firstWriteEntered, releaseFirstWrite);

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            RetryPolicy.noRetry(),
            () -> 0L);

    AtomicReference<JobOutcome> outcome0 = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> outcome1 = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> outcome2 = new AtomicReference<JobOutcome>();
    CountDownLatch allCallbacks = new CountDownLatch(3);

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "in-flight",
                labelsOf("J0", 1),
                o -> {
                  outcome0.set(o);
                  allCallbacks.countDown();
                })));
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "queued-1",
                labelsOf("J1", 1),
                o -> {
                  outcome1.set(o);
                  allCallbacks.countDown();
                })));
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "queued-2",
                labelsOf("J2", 1),
                o -> {
                  outcome2.set(o);
                  allCallbacks.countDown();
                })));

    queue.shutdown();
    assertTrue(queue.isShutdown());
    // Submissions after shutdown are rejected immediately.
    assertFalse(queue.submit(QueuedJob.label("post-shutdown", labelsOf("J3", 1), o -> {})));

    // Unblock the in-flight write so consumer finishes it and drains queued-1 & queued-2.
    releaseFirstWrite.countDown();
    assertTrue(allCallbacks.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(queue.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Only the in-flight job was written; queued jobs received INTERNAL shutting down outcomes.
    assertEquals(1, transport.writes.size());
    assertTrue(outcome0.get().isOk());

    assertFalse(outcome1.get().isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, outcome1.get().code());
    assertTrue(outcome1.get().message().toLowerCase().contains("shutting down"));

    assertFalse(outcome2.get().isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, outcome2.get().code());
    assertTrue(outcome2.get().message().toLowerCase().contains("shutting down"));
  }

  @Test
  public void shutdownInterruptsRetryBackoffAndDrainsRemainingJobs() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);

    FakeTransport transport = new FakeTransport();
    transport.scriptFailure(
        new PrintTransportException(
            PrintTransportException.Kind.QUEUE_NOT_FOUND,
            "Raw print queue not found: 'ARGOX_RAW'"));

    CountDownLatch sleepingInBackoff = new CountDownLatch(1);
    RetryPolicy blockingSleeperPolicy =
        RetryPolicy.defaults(
            ms -> {
              sleepingInBackoff.countDown();
              // Block until interrupted by shutdown().
              new CountDownLatch(1).await();
            });

    queue =
        new LabelJobQueue(
            profile,
            transport,
            rowPrinter,
            blockingSleeperPolicy,
            () -> 0L);

    AtomicReference<JobOutcome> outcome1 = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> outcome2 = new AtomicReference<JobOutcome>();
    CountDownLatch bothDone = new CountDownLatch(2);

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "retrying",
                labelsOf("R1", 1),
                o -> {
                  outcome1.set(o);
                  bothDone.countDown();
                })));
    assertTrue(sleepingInBackoff.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "behind-retry",
                labelsOf("R2", 1),
                o -> {
                  outcome2.set(o);
                  bothDone.countDown();
                })));

    queue.shutdown();
    assertTrue(bothDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(queue.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(1, transport.writes.size());
    assertEquals(JobOutcome.CODE_INTERNAL, outcome1.get().code());
    assertEquals(JobOutcome.CODE_INTERNAL, outcome2.get().code());
  }

  @Test
  public void calibrateJobWritesCalibrationBytesAndReportsOneRowZeroLabels() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    LabelRowPrinter rowPrinter = new LabelRowPrinter(profile);
    byte[] expected = rowPrinter.calibrationBytes();

    FakeTransport transport = new FakeTransport();
    AtomicLong clock = new AtomicLong(10L);
    transport.onWriteHook = bytes -> clock.addAndGet(15L);

    queue = new LabelJobQueue(profile, transport, rowPrinter, RetryPolicy.noRetry(), clock::get);

    CountDownLatch done = new CountDownLatch(1);
    AtomicReference<JobOutcome> result = new AtomicReference<JobOutcome>();
    assertTrue(
        queue.submit(
            QueuedJob.calibrate(
                "cal-1",
                outcome -> {
                  result.set(outcome);
                  done.countDown();
                })));

    assertTrue(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, transport.writes.size());
    assertArrayEquals(expected, transport.writes.get(0));
    assertTrue(result.get().isOk());
    assertEquals(1, result.get().rows());
    assertEquals(0, result.get().labels());
    assertEquals(15L, result.get().ms());
  }

  @Test
  public void renderOrEncodeFailureReturnsInternalWithoutWritingAndContinues() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    FakeTransport transport = new FakeTransport();
    AtomicInteger encodeCalls = new AtomicInteger(0);

    LabelJobQueue.PayloadEncoder flakyEncoder =
        job -> {
          if (encodeCalls.incrementAndGet() == 1) {
            throw new IllegalStateException("font failure");
          }
          return new LabelJobQueue.EncodedPayload(new byte[] {1, 2, 3}, 1);
        };

    queue =
        new LabelJobQueue(
            profile, transport, flakyEncoder, RetryPolicy.noRetry(), () -> 0L);

    CountDownLatch bothDone = new CountDownLatch(2);
    AtomicReference<JobOutcome> firstOutcome = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> secondOutcome = new AtomicReference<JobOutcome>();

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "bad-encode",
                labelsOf("X", 1),
                o -> {
                  firstOutcome.set(o);
                  bothDone.countDown();
                })));
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "good-encode",
                labelsOf("Y", 1),
                o -> {
                  secondOutcome.set(o);
                  bothDone.countDown();
                })));

    assertTrue(bothDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, transport.writes.size());
    assertArrayEquals(new byte[] {1, 2, 3}, transport.writes.get(0));

    assertFalse(firstOutcome.get().isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, firstOutcome.get().code());
    assertTrue(firstOutcome.get().message().contains("font failure"));

    assertTrue(secondOutcome.get().isOk());
    assertEquals(1, secondOutcome.get().rows());
  }

  @Test
  public void errorFromEncoderDeliversOneInternalOutcomeAndQueueKeepsWorking() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    FakeTransport transport = new FakeTransport();
    AtomicInteger encodeCalls = new AtomicInteger(0);

    LabelJobQueue.PayloadEncoder erroringEncoder =
        job -> {
          if (encodeCalls.incrementAndGet() == 1) {
            throw new LinkageError("simulated font/AWT linkage error");
          }
          return new LabelJobQueue.EncodedPayload(new byte[] {9, 8, 7}, 1);
        };

    queue =
        new LabelJobQueue(
            profile, transport, erroringEncoder, RetryPolicy.noRetry(), () -> 0L);

    CountDownLatch bothDone = new CountDownLatch(2);
    AtomicInteger firstCallbackCount = new AtomicInteger(0);
    AtomicReference<JobOutcome> firstOutcome = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> secondOutcome = new AtomicReference<JobOutcome>();

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "encoder-error",
                labelsOf("X", 1),
                o -> {
                  firstCallbackCount.incrementAndGet();
                  firstOutcome.set(o);
                  bothDone.countDown();
                })));
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "after-encoder-error",
                labelsOf("Y", 1),
                o -> {
                  secondOutcome.set(o);
                  bothDone.countDown();
                })));

    assertTrue(bothDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, firstCallbackCount.get());
    assertFalse(firstOutcome.get().isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, firstOutcome.get().code());
    assertTrue(firstOutcome.get().message().contains("simulated font/AWT linkage error"));

    assertTrue(secondOutcome.get().isOk());
    assertEquals(1, transport.writes.size());
    assertArrayEquals(new byte[] {9, 8, 7}, transport.writes.get(0));
  }

  @Test
  public void errorFromTransportDeliversOneInternalOutcomeAndQueueKeepsWorking() throws Exception {
    LabelPrinterProfile profile = profileWithCapacity(5);
    AtomicInteger writeCalls = new AtomicInteger(0);
    RawPrintTransport erroringTransport =
        data -> {
          if (writeCalls.incrementAndGet() == 1) {
            throw new AssertionError("simulated native spooler error");
          }
        };

    queue =
        new LabelJobQueue(
            profile,
            erroringTransport,
            job -> new LabelJobQueue.EncodedPayload(new byte[] {4, 5}, 1),
            RetryPolicy.noRetry(),
            () -> 0L);

    CountDownLatch bothDone = new CountDownLatch(2);
    AtomicReference<JobOutcome> firstOutcome = new AtomicReference<JobOutcome>();
    AtomicReference<JobOutcome> secondOutcome = new AtomicReference<JobOutcome>();

    assertTrue(
        queue.submit(
            QueuedJob.label(
                "transport-error",
                labelsOf("X", 1),
                o -> {
                  firstOutcome.set(o);
                  bothDone.countDown();
                })));
    assertTrue(
        queue.submit(
            QueuedJob.label(
                "after-transport-error",
                labelsOf("Y", 1),
                o -> {
                  secondOutcome.set(o);
                  bothDone.countDown();
                })));

    assertTrue(bothDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertFalse(firstOutcome.get().isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, firstOutcome.get().code());
    assertTrue(secondOutcome.get().isOk());
    assertEquals(2, writeCalls.get());
  }

  @Test
  public void printerUnavailableClassificationUsesTypedKindNotMessageStrings() {
    assertTrue(
        LabelJobQueue.isPrinterUnavailable(
            new PrintTransportException(
                PrintTransportException.Kind.QUEUE_NOT_FOUND,
                "arbitrary message without keywords")));
    assertTrue(
        LabelJobQueue.isPrinterUnavailable(
            new PrintTransportException(
                PrintTransportException.Kind.UNAVAILABLE,
                "Failed writing to raw print queue 'ARGOX_RAW'",
                new PrintException("Printer could not start doc."))));
    // Queue name containing "OFFLINE" / "NOT FOUND" must NOT trigger false positive on WRITE_FAILED.
    assertFalse(
        LabelJobQueue.isPrinterUnavailable(
            new PrintTransportException(
                PrintTransportException.Kind.WRITE_FAILED,
                "Failed writing to raw print queue 'ARGOX_OFFLINE_BACKUP'",
                new PrintException("queue not found offline unavailable"))));
    assertFalse(
        LabelJobQueue.isPrinterUnavailable(
            new PrintTransportException("Spooler rejected document")));
    assertFalse(LabelJobQueue.isPrinterUnavailable(null));
  }

  @Test
  public void queuedJobToStringNeverIncludesLabelText() {
    QueuedJob job =
        QueuedJob.label(
            "job-secret",
            Collections.singletonList(
                new LabelData("BAR", "12:00", "Meja 9", "SECRET ITEM", "1/1", "Alice", "no ice")),
            o -> {});
    String s = job.toString();
    assertTrue(s.contains("job-secret"));
    assertFalse(s.contains("SECRET ITEM"));
    assertFalse(s.contains("Alice"));
    assertFalse(s.contains("no ice"));
  }

  private static final class FakeTransport implements RawPrintTransport {
    final List<byte[]> writes = new CopyOnWriteArrayList<byte[]>();
    final List<PrintTransportException> scriptedFailures =
        Collections.synchronizedList(new ArrayList<PrintTransportException>());
    final AtomicInteger inFlightWrites = new AtomicInteger(0);
    final AtomicInteger maxConcurrentWrites = new AtomicInteger(0);
    volatile java.util.function.Consumer<byte[]> onWriteHook;

    void scriptFailure(PrintTransportException ex) {
      scriptedFailures.add(ex);
    }

    void blockFirstWrite(CountDownLatch entered, CountDownLatch release) {
      AtomicBoolean first = new AtomicBoolean(true);
      this.onWriteHook =
          bytes -> {
            if (first.compareAndSet(true, false)) {
              entered.countDown();
              boolean interrupted = false;
              long deadlineNanos =
                  System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
              try {
                while (true) {
                  long remainingNanos = deadlineNanos - System.nanoTime();
                  if (remainingNanos <= 0L) {
                    throw new RuntimeException("timed out waiting to release blocked write");
                  }
                  try {
                    if (release.await(remainingNanos, TimeUnit.NANOSECONDS)) {
                      return;
                    }
                    throw new RuntimeException("timed out waiting to release blocked write");
                  } catch (InterruptedException e) {
                    // Simulate blocking javax.print I/O that completes before noticing interrupt.
                    interrupted = true;
                  }
                }
              } finally {
                if (interrupted) {
                  Thread.currentThread().interrupt();
                }
              }
            }
          };
    }

    @Override
    public void write(byte[] data) throws PrintTransportException {
      int concurrent = inFlightWrites.incrementAndGet();
      maxConcurrentWrites.accumulateAndGet(concurrent, Math::max);
      try {
        byte[] copy = Arrays.copyOf(data, data.length);
        writes.add(copy);

        java.util.function.Consumer<byte[]> hook = this.onWriteHook;
        if (hook != null) {
          hook.accept(copy);
        }

        PrintTransportException failure = null;
        synchronized (scriptedFailures) {
          if (!scriptedFailures.isEmpty()) {
            failure = scriptedFailures.remove(0);
          }
        }
        if (failure != null) {
          throw failure;
        }
      } finally {
        inFlightWrites.decrementAndGet();
      }
    }
  }
}
