package id.modefashion.printer.document;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import id.modefashion.printer.label.JobOutcome;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;

public class DocumentJobQueueTest {
  private static final long WAIT_SECONDS = 5L;

  private DocumentJobQueue queue;

  @After
  public void tearDown() throws Exception {
    if (queue != null) {
      queue.shutdown();
      assertTrue(queue.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
    }
  }

  private static DocumentPrinterProfile profile(int capacity) {
    return new DocumentPrinterProfile("receipt-printer", "FAKE_DOC_QUEUE", capacity);
  }

  private static DocumentJob job(String jobId, int copies, DocumentLine... lines) {
    return new DocumentJob(
        jobId,
        "receipt-printer",
        new DocumentData(DocumentKind.RECEIPT, 42, Arrays.asList(lines), copies));
  }

  private static DocumentJob simpleJob(String jobId, String text) {
    return job(jobId, 1, new DocumentLine(text, DocumentLineStyle.NORMAL));
  }

  private static final class RecordingTransport implements RawPrintTransport {
    final List<byte[]> writes = new CopyOnWriteArrayList<byte[]>();
    final List<PrintTransportException> failures =
        new CopyOnWriteArrayList<PrintTransportException>();
    final List<String> writeThreads = new CopyOnWriteArrayList<String>();
    final AtomicInteger writeCalls = new AtomicInteger(0);
    volatile CountDownLatch writeEntered;
    volatile CountDownLatch releaseWrite;
    volatile boolean blockWrites;
    volatile long advanceClockMillisOnWrite;
    final AtomicLong clock;

    RecordingTransport(AtomicLong clock) {
      this.clock = clock;
    }

    @Override
    public void write(byte[] bytes) throws PrintTransportException {
      int call = writeCalls.incrementAndGet();
      writeThreads.add(Thread.currentThread().getName());
      if (writeEntered != null) {
        writeEntered.countDown();
      }
      if (blockWrites && releaseWrite != null) {
        // Mimic a slow OS spooler: ignore shutdown interrupts until released.
        while (true) {
          try {
            releaseWrite.await();
            break;
          } catch (InterruptedException ignored) {
            // keep waiting for explicit test release
          }
        }
      }
      if (advanceClockMillisOnWrite > 0L && clock != null) {
        clock.addAndGet(advanceClockMillisOnWrite);
      }
      if (call <= failures.size()) {
        throw failures.get(call - 1);
      }
      writes.add(bytes.clone());
    }
  }

  private static final class RecordingOutcomes {
    final List<JobOutcome> outcomes = new CopyOnWriteArrayList<JobOutcome>();
    final CountDownLatch first;
    final CountDownLatch all;
    final AtomicInteger callbackCount = new AtomicInteger(0);

    RecordingOutcomes(int expected) {
      this.first = new CountDownLatch(1);
      this.all = new CountDownLatch(expected);
    }

    id.modefashion.printer.label.JobOutcome[] awaitAll() throws InterruptedException {
      assertTrue(
          "timed out waiting for document outcomes", all.await(WAIT_SECONDS, TimeUnit.SECONDS));
      return outcomes.toArray(new JobOutcome[0]);
    }

    void callback(JobOutcome outcome) {
      callbackCount.incrementAndGet();
      outcomes.add(outcome);
      first.countDown();
      all.countDown();
    }
  }

  @Test
  public void encodesOnceWritesOnceAndReportsRowsAndElapsedMillis() throws Exception {
    AtomicLong clock = new AtomicLong(1_000L);
    RecordingTransport transport = new RecordingTransport(clock);
    transport.advanceClockMillisOnWrite = 25L;
    DocumentEscPosEncoder encoder = new DocumentEscPosEncoder();
    AtomicInteger encodeCalls = new AtomicInteger(0);
    queue =
        new DocumentJobQueue(
            profile(5),
            transport,
            jobToEncode -> {
              encodeCalls.incrementAndGet();
              return encoder.encode(jobToEncode);
            },
            RetryPolicy.noRetry(),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(1);
    DocumentJob job =
        job(
            "job-ok",
            2,
            new DocumentLine("*** COPY / REPRINT ***", DocumentLineStyle.LARGE),
            new DocumentLine("Total 25.000", DocumentLineStyle.NORMAL));

    assertTrue(queue.submit(job, outcomes::callback));
    JobOutcome[] got = outcomes.awaitAll();

    assertEquals(1, got.length);
    assertEquals(1, outcomes.callbackCount.get());
    assertTrue(got[0].isOk());
    assertEquals(4, got[0].rows());
    assertEquals(0, got[0].labels());
    assertEquals(25L, got[0].ms());
    assertEquals(1, encodeCalls.get());
    assertEquals(1, transport.writeCalls.get());
    assertArrayEquals(encoder.encode(job).bytes(), transport.writes.get(0));
    assertEquals(
        Collections.singletonList("document-queue-receipt-printer"), transport.writeThreads);
  }

  @Test
  public void retriesUnavailablePrinterWithBackoffThenSucceeds() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    transport.failures.add(
        new PrintTransportException(PrintTransportException.Kind.UNAVAILABLE, "spooler warming up"));
    transport.failures.add(
        new PrintTransportException(PrintTransportException.Kind.QUEUE_NOT_FOUND, "queue missing"));
    List<Long> sleeps = new ArrayList<Long>();
    queue =
        new DocumentJobQueue(
            profile(5),
            transport,
            new DocumentEscPosEncoder()::encode,
            new RetryPolicy(2, new long[] {500L, 1500L}, sleeps::add),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(1);
    assertTrue(queue.submit(simpleJob("job-retry", "x"), outcomes::callback));
    JobOutcome[] got = outcomes.awaitAll();

    assertTrue(got[0].isOk());
    assertEquals(3, transport.writeCalls.get());
    assertEquals(Arrays.asList(500L, 1500L), sleeps);
    assertEquals(1, transport.writes.size());
  }

  @Test
  public void exhaustsUnavailableRetriesAndReturnsPrinterUnavailable() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    for (int i = 0; i < 3; i++) {
      transport.failures.add(
          new PrintTransportException(PrintTransportException.Kind.UNAVAILABLE, "offline"));
    }
    List<Long> sleeps = new ArrayList<Long>();
    queue =
        new DocumentJobQueue(
            profile(5),
            transport,
            new DocumentEscPosEncoder()::encode,
            new RetryPolicy(2, new long[] {10L, 20L}, sleeps::add),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(1);
    assertTrue(queue.submit(simpleJob("job-offline", "x"), outcomes::callback));
    JobOutcome[] got = outcomes.awaitAll();

    assertFalse(got[0].isOk());
    assertEquals(JobOutcome.CODE_PRINTER_UNAVAILABLE, got[0].code());
    assertEquals("offline", got[0].message());
    assertEquals(3, transport.writeCalls.get());
    assertEquals(Arrays.asList(10L, 20L), sleeps);
  }

  @Test
  public void deterministicWriteFailureIsNotRetried() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    transport.failures.add(
        new PrintTransportException(PrintTransportException.Kind.WRITE_FAILED, "driver rejected"));
    List<Long> sleeps = new ArrayList<Long>();
    RetryPolicy retry = new RetryPolicy(2, new long[] {10L, 20L}, sleeps::add);
    queue =
        new DocumentJobQueue(
            profile(5), transport, new DocumentEscPosEncoder()::encode, retry, clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(1);
    assertTrue(queue.submit(simpleJob("job-failed", "x"), outcomes::callback));
    JobOutcome[] got = outcomes.awaitAll();

    assertFalse(got[0].isOk());
    assertEquals(JobOutcome.CODE_PRINT_FAILED, got[0].code());
    assertEquals("driver rejected", got[0].message());
    assertEquals(1, transport.writeCalls.get());
    assertTrue(sleeps.isEmpty());
  }

  @Test
  public void encodeFailureReturnsInternalWithoutWriting() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    queue =
        new DocumentJobQueue(
            profile(5),
            transport,
            job -> {
              throw new IllegalStateException("encoder exploded");
            },
            RetryPolicy.noRetry(),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(1);
    assertTrue(queue.submit(simpleJob("job-encode-fail", "x"), outcomes::callback));
    JobOutcome[] got = outcomes.awaitAll();

    assertFalse(got[0].isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, got[0].code());
    assertTrue(got[0].message().contains("Failed to render or encode document job"));
    assertEquals(0, transport.writeCalls.get());
  }

  @Test
  public void queueFullRejectsNewSubmitWithoutInvokingCallback() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    transport.blockWrites = true;
    transport.writeEntered = new CountDownLatch(1);
    transport.releaseWrite = new CountDownLatch(1);
    queue =
        new DocumentJobQueue(
            profile(1),
            transport,
            new DocumentEscPosEncoder()::encode,
            RetryPolicy.noRetry(),
            clock::get);

    RecordingOutcomes firstTwo = new RecordingOutcomes(2);
    RecordingOutcomes rejected = new RecordingOutcomes(1);

    assertTrue(queue.submit(simpleJob("job-1", "first"), firstTwo::callback));
    assertTrue(transport.writeEntered.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertTrue(queue.submit(simpleJob("job-2", "second"), firstTwo::callback));
    assertFalse(queue.submit(simpleJob("job-3", "third"), rejected::callback));
    assertEquals(1, queue.queueSize());

    transport.releaseWrite.countDown();
    JobOutcome[] got = firstTwo.awaitAll();
    assertEquals(2, got.length);
    assertTrue(got[0].isOk());
    assertTrue(got[1].isOk());
    assertEquals(0, rejected.callbackCount.get());
    assertEquals(2, transport.writeCalls.get());
    assertEquals(2, firstTwo.callbackCount.get());
  }

  @Test
  public void processesJobsStrictlyFifoSingleConsumer() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(new AtomicLong(0L));
    queue =
        new DocumentJobQueue(
            profile(10),
            transport,
            new DocumentEscPosEncoder()::encode,
            RetryPolicy.noRetry(),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(3);
    assertTrue(queue.submit(simpleJob("job-a", "AAAA"), outcomes::callback));
    assertTrue(queue.submit(simpleJob("job-b", "BBBB"), outcomes::callback));
    assertTrue(queue.submit(simpleJob("job-c", "CCCC"), outcomes::callback));
    outcomes.awaitAll();

    assertEquals(3, transport.writes.size());
    for (int i = 0; i < 3; i++) {
      String marker = new String[] {"AAAA", "BBBB", "CCCC"}[i];
      String written =
          new String(transport.writes.get(i), java.nio.charset.StandardCharsets.US_ASCII);
      assertTrue("write " + i + " should contain " + marker, written.contains(marker));
    }
  }

  @Test
  public void shutdownDrainsQueuedJobsWithInternalAndRejectsFurtherSubmit() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    transport.blockWrites = true;
    transport.writeEntered = new CountDownLatch(1);
    transport.releaseWrite = new CountDownLatch(1);
    queue =
        new DocumentJobQueue(
            profile(3),
            transport,
            new DocumentEscPosEncoder()::encode,
            RetryPolicy.noRetry(),
            clock::get);

    RecordingOutcomes outcomes = new RecordingOutcomes(2);
    assertTrue(queue.submit(simpleJob("job-inflight", "first"), outcomes::callback));
    assertTrue(transport.writeEntered.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertTrue(queue.submit(simpleJob("job-queued", "second"), outcomes::callback));

    queue.shutdown();
    transport.releaseWrite.countDown();
    JobOutcome[] got = outcomes.awaitAll();

    assertEquals(2, got.length);
    // In-flight job finished its write; queued job was drained on shutdown.
    assertTrue(got[0].isOk());
    assertFalse(got[1].isOk());
    assertEquals(JobOutcome.CODE_INTERNAL, got[1].code());
    assertEquals("Queue shutting down", got[1].message());
    assertEquals(2, outcomes.callbackCount.get());

    RecordingOutcomes afterShutdown = new RecordingOutcomes(1);
    assertFalse(queue.submit(simpleJob("job-after", "third"), afterShutdown::callback));
    assertEquals(0, afterShutdown.callbackCount.get());
    assertTrue(queue.isShutdown());
    assertTrue(queue.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
  }

  @Test
  public void callbackExceptionDoesNotStopConsumerOrDuplicateCallback() throws Exception {
    AtomicLong clock = new AtomicLong(0L);
    RecordingTransport transport = new RecordingTransport(clock);
    queue =
        new DocumentJobQueue(
            profile(5),
            transport,
            new DocumentEscPosEncoder()::encode,
            RetryPolicy.noRetry(),
            clock::get);

    final AtomicInteger firstCallbackCount = new AtomicInteger(0);
    final CountDownLatch done = new CountDownLatch(2);
    final List<String> secondOutcomes = new CopyOnWriteArrayList<String>();
    assertTrue(
        queue.submit(
            simpleJob("job-callback-1", "first"),
            outcome -> {
              firstCallbackCount.incrementAndGet();
              done.countDown();
              throw new RuntimeException("callback exploded");
            }));
    assertTrue(
        queue.submit(
            simpleJob("job-callback-2", "second"),
            outcome -> {
              secondOutcomes.add(outcome.isOk() ? "OK" : outcome.code());
              done.countDown();
            }));

    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, firstCallbackCount.get());
    assertEquals(Collections.singletonList("OK"), secondOutcomes);
    assertEquals(2, transport.writeCalls.get());
  }

  @Test
  public void validatesSubmitArguments() {
    try {
      queue = new DocumentJobQueue(profile(1), new RecordingTransport(new AtomicLong(0L)),
          new DocumentEscPosEncoder()::encode, RetryPolicy.noRetry(), System::currentTimeMillis);
      queue.submit(null, outcome -> {});
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      assertEquals("job must not be null", expected.getMessage());
    }
    try {
      queue.submit(simpleJob("j", "x"), null);
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      assertEquals("callback must not be null", expected.getMessage());
    }
  }
}
