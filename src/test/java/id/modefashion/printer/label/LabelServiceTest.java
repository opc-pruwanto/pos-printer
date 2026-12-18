package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.junit.After;
import org.junit.Test;

public class LabelServiceTest {

  private static final long TIMEOUT_SECONDS = 5L;
  private static final String TEST_TOKEN = "test-secret-token";

  private LabelService service;

  @After
  public void tearDown() throws Exception {
    if (service != null) {
      service.shutdown();
      assertTrue(
          "all label queues should terminate promptly after shutdown",
          service.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    }
  }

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

  private static final class FakeTransport implements RawPrintTransport {
    final AtomicInteger writeCount = new AtomicInteger(0);
    final List<byte[]> written = new CopyOnWriteArrayList<byte[]>();
    volatile Runnable beforeWrite;

    @Override
    public void write(byte[] bytes) throws PrintTransportException {
      Runnable hook = beforeWrite;
      if (hook != null) {
        hook.run();
      }
      writeCount.incrementAndGet();
      written.add(bytes);
    }
  }

  private static LabelPrinterProfile profile(String id, int capacity) {
    return new LabelPrinterProfile(
        id,
        "FAKE_QUEUE_" + id,
        LabelPrinterProfile.DEFAULT_LANGUAGE,
        LabelPrinterProfile.DEFAULT_DPI,
        LabelGeometry.defaults(),
        LabelPrinterProfile.DEFAULT_LIFT_MM,
        LabelPrinterProfile.DEFAULT_IMAGE_MODULE,
        capacity);
  }

  private static LabelPrinterProfile.LoadResult loadResult(
      String token, int maxLabels, LabelPrinterProfile... profiles) {
    Map<String, LabelPrinterProfile> map = new LinkedHashMap<String, LabelPrinterProfile>();
    for (LabelPrinterProfile p : profiles) {
      map.put(p.id(), p);
    }
    return new LabelPrinterProfile.LoadResult(
        map, Collections.<LabelPrinterProfile.InvalidProfile>emptyList(), token, maxLabels);
  }

  private static Function<LabelPrinterProfile, LabelJobQueue> fakeQueueFactory(
      final RawPrintTransport transport, final Clock clock) {
    return new Function<LabelPrinterProfile, LabelJobQueue>() {
      @Override
      public LabelJobQueue apply(LabelPrinterProfile p) {
        return new LabelJobQueue(
            p,
            transport,
            new LabelRowPrinter(p),
            RetryPolicy.defaults(ms -> {}),
            clock);
      }
    };
  }

  private static String labelRequestJson(String jobId, String printer, String token, int count) {
    StringBuilder sb = new StringBuilder();
    sb.append("{\"v\":1,\"type\":\"label\",\"jobId\":\"").append(jobId).append("\",");
    sb.append("\"printer\":\"").append(printer).append("\",");
    sb.append("\"token\":\"").append(token).append("\",");
    sb.append("\"labels\":[");
    for (int i = 1; i <= count; i++) {
      if (i > 1) {
        sb.append(',');
      }
      sb.append("{\"station\":\"BAR\",\"time\":\"14:32\",\"orderRef\":\"Meja 12\",")
          .append("\"itemName\":\"ES KOPI #").append(i).append("\",")
          .append("\"unit\":\"").append(i).append("/").append(count).append("\"}");
    }
    sb.append("]}");
    return sb.toString();
  }

  private static String calibrateRequestJson(String jobId, String printer, String token) {
    return "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\""
        + jobId
        + "\",\"printer\":\""
        + printer
        + "\",\"token\":\""
        + token
        + "\"}";
  }

  private static JsonObject parseJson(String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }

  @Test
  public void okPathRepliesOnceWithRowsAndLabels() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    transport.beforeWrite = () -> clock.advance(Duration.ofMillis(42));
    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(1);
    service.handle(
        labelRequestJson("job-ok-1", "argox1", TEST_TOKEN, 3),
        reply -> {
          replies.add(reply);
          done.countDown();
        });

    assertTrue("expected reply within timeout", done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, replies.size());
    assertEquals(1, transport.writeCount.get());

    JsonObject obj = parseJson(replies.get(0));
    assertEquals(1, obj.get("v").getAsInt());
    assertEquals("job-ok-1", obj.get("jobId").getAsString());
    assertEquals("ok", obj.get("status").getAsString());
    assertEquals(2, obj.get("rows").getAsInt());
    assertEquals(3, obj.get("labels").getAsInt());
    assertEquals(42L, obj.get("ms").getAsLong());
  }

  @Test
  public void badRequestsReplyOnceWithErrorAndNeverWrite() {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new LabelService(
            loadResult(TEST_TOKEN, 2, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            clock);

    // 1. Wrong token -> UNAUTHORIZED
    List<String> authReplies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("j-unauth", "argox1", "wrong-token", 1), authReplies::add);
    assertEquals(1, authReplies.size());
    JsonObject authErr = parseJson(authReplies.get(0));
    assertEquals("error", authErr.get("status").getAsString());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, authErr.get("code").getAsString());
    assertEquals("j-unauth", authErr.get("jobId").getAsString());

    // 2. Unknown printer -> UNKNOWN_PRINTER
    List<String> unknownReplies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("j-unk", "no-such", TEST_TOKEN, 1), unknownReplies::add);
    assertEquals(1, unknownReplies.size());
    assertEquals(
        LabelProtocol.CODE_UNKNOWN_PRINTER,
        parseJson(unknownReplies.get(0)).get("code").getAsString());

    // 3. Too many labels -> TOO_MANY_LABELS
    List<String> tooManyReplies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("j-many", "argox1", TEST_TOKEN, 3), tooManyReplies::add);
    assertEquals(1, tooManyReplies.size());
    assertEquals(
        LabelProtocol.CODE_TOO_MANY_LABELS,
        parseJson(tooManyReplies.get(0)).get("code").getAsString());

    // 4. Malformed label request (empty labels array) -> BAD_REQUEST
    List<String> badReplies = new CopyOnWriteArrayList<String>();
    service.handle(
        "{\"v\":1,\"type\":\"label\",\"jobId\":\"j-bad\",\"printer\":\"argox1\",\"token\":\""
            + TEST_TOKEN
            + "\",\"labels\":[]}",
        badReplies::add);
    assertEquals(1, badReplies.size());
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        parseJson(badReplies.get(0)).get("code").getAsString());

    assertEquals(0, transport.writeCount.get());
  }

  @Test
  public void queueFullRepliesImmediatelyAndReleasesJobIdForRetry() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    CountDownLatch firstWriteStarted = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger(0);
    transport.beforeWrite =
        () -> {
          if (calls.incrementAndGet() == 1) {
            firstWriteStarted.countDown();
            try {
              releaseFirstWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };

    // Capacity 1: 1 job executing in write() + 1 job waiting in queue => 3rd job gets QUEUE_FULL.
    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 1)),
            fakeQueueFactory(transport, clock),
            clock);

    CountDownLatch job1Done = new CountDownLatch(1);
    CountDownLatch job2Done = new CountDownLatch(1);
    List<String> job1Replies = new CopyOnWriteArrayList<String>();
    List<String> job2Replies = new CopyOnWriteArrayList<String>();
    List<String> job3Replies = new CopyOnWriteArrayList<String>();

    service.handle(
        labelRequestJson("j-full-1", "argox1", TEST_TOKEN, 1),
        r -> {
          job1Replies.add(r);
          job1Done.countDown();
        });
    assertTrue(
        "first job should enter transport.write()",
        firstWriteStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Occupies the single slot in the bounded queue.
    service.handle(
        labelRequestJson("j-full-2", "argox1", TEST_TOKEN, 1),
        r -> {
          job2Replies.add(r);
          job2Done.countDown();
        });

    // Queue is now full -> immediate synchronous QUEUE_FULL error reply.
    service.handle(labelRequestJson("j-full-3", "argox1", TEST_TOKEN, 1), job3Replies::add);
    assertEquals(1, job3Replies.size());
    JsonObject fullErr = parseJson(job3Replies.get(0));
    assertEquals("error", fullErr.get("status").getAsString());
    assertEquals(LabelProtocol.CODE_QUEUE_FULL, fullErr.get("code").getAsString());
    assertEquals("j-full-3", fullErr.get("jobId").getAsString());

    // Let jobs 1 and 2 finish.
    releaseFirstWrite.countDown();
    assertTrue(job1Done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(job2Done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals("ok", parseJson(job1Replies.get(0)).get("status").getAsString());
    assertEquals("ok", parseJson(job2Replies.get(0)).get("status").getAsString());

    // Retrying with the SAME jobId ("j-full-3") must run and succeed because QUEUE_FULL was not
    // cached.
    CountDownLatch retryDone = new CountDownLatch(1);
    List<String> retryReplies = new CopyOnWriteArrayList<String>();
    service.handle(
        labelRequestJson("j-full-3", "argox1", TEST_TOKEN, 1),
        r -> {
          retryReplies.add(r);
          retryDone.countDown();
        });
    assertTrue(retryDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, retryReplies.size());
    assertEquals("ok", parseJson(retryReplies.get(0)).get("status").getAsString());
    assertEquals(3, transport.writeCount.get());
  }

  @Test
  public void duplicateJobIdAfterCompletionReturnsCachedReplyWithoutSecondSubmit()
      throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            clock);

    CountDownLatch firstDone = new CountDownLatch(1);
    List<String> firstReplies = new CopyOnWriteArrayList<String>();
    String request = labelRequestJson("job-dup-done", "argox1", TEST_TOKEN, 2);
    service.handle(
        request,
        r -> {
          firstReplies.add(r);
          firstDone.countDown();
        });
    assertTrue(firstDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, firstReplies.size());
    assertEquals(1, transport.writeCount.get());

    // Repeat within 10 min -> returns identical cached reply without writing again.
    clock.advance(Duration.ofMinutes(5));
    List<String> secondReplies = new CopyOnWriteArrayList<String>();
    service.handle(request, secondReplies::add);
    assertEquals(1, secondReplies.size());
    assertEquals(firstReplies.get(0), secondReplies.get(0));
    assertEquals(1, transport.writeCount.get());

    // After 10 min TTL expires -> treated as a fresh job and prints again.
    clock.advance(Duration.ofMinutes(6));
    CountDownLatch thirdDone = new CountDownLatch(1);
    List<String> thirdReplies = new CopyOnWriteArrayList<String>();
    service.handle(
        request,
        r -> {
          thirdReplies.add(r);
          thirdDone.countDown();
        });
    assertTrue(thirdDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, thirdReplies.size());
    assertEquals("ok", parseJson(thirdReplies.get(0)).get("status").getAsString());
    assertEquals(2, transport.writeCount.get());
  }

  @Test
  public void duplicateJobIdWhileInFlightRepliesOnceToEachRequesterAndPrintsOnce()
      throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    CountDownLatch writeStarted = new CountDownLatch(1);
    CountDownLatch releaseWrite = new CountDownLatch(1);
    transport.beforeWrite =
        () -> {
          writeStarted.countDown();
          try {
            releaseWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
        };

    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            clock);

    String request = labelRequestJson("job-inflight", "argox1", TEST_TOKEN, 2);
    CountDownLatch bothReplied = new CountDownLatch(2);
    List<String> repliesA = new CopyOnWriteArrayList<String>();
    List<String> repliesB = new CopyOnWriteArrayList<String>();

    service.handle(
        request,
        r -> {
          repliesA.add(r);
          bothReplied.countDown();
        });
    assertTrue(writeStarted.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Duplicate arrives while first is blocked in transport.write().
    service.handle(
        request,
        r -> {
          repliesB.add(r);
          bothReplied.countDown();
        });

    assertEquals(0, repliesA.size());
    assertEquals(0, repliesB.size());

    releaseWrite.countDown();
    assertTrue(bothReplied.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals(1, repliesA.size());
    assertEquals(1, repliesB.size());
    assertEquals(repliesA.get(0), repliesB.get(0));
    assertEquals("ok", parseJson(repliesA.get(0)).get("status").getAsString());
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void calibrateFromGuiBypassesEmptyTokenAndUsesSameQueuePath() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    // Empty token disables WebSocket requests, but GUI calibrate still works.
    service =
        new LabelService(
            loadResult("", 40, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            clock);

    // WebSocket calibrate is refused with UNAUTHORIZED.
    List<String> wsReplies = new CopyOnWriteArrayList<String>();
    service.handle(calibrateRequestJson("ws-cal-1", "argox1", ""), wsReplies::add);
    assertEquals(1, wsReplies.size());
    assertEquals(
        LabelProtocol.CODE_UNAUTHORIZED, parseJson(wsReplies.get(0)).get("code").getAsString());
    assertEquals(0, transport.writeCount.get());

    // Local GUI calibrate bypasses token and prints 1 calibration row.
    CountDownLatch guiDone = new CountDownLatch(1);
    List<String> guiReplies = new CopyOnWriteArrayList<String>();
    service.calibrate(
        "argox1",
        r -> {
          guiReplies.add(r);
          guiDone.countDown();
        });
    assertTrue(guiDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, guiReplies.size());
    assertEquals(1, transport.writeCount.get());

    JsonObject ok = parseJson(guiReplies.get(0));
    assertEquals("ok", ok.get("status").getAsString());
    assertEquals(1, ok.get("rows").getAsInt());
    assertEquals(0, ok.get("labels").getAsInt());

    // Unknown profile on GUI calibrate replies UNKNOWN_PRINTER.
    List<String> unknownReplies = new CopyOnWriteArrayList<String>();
    service.calibrate("missing", unknownReplies::add);
    assertEquals(1, unknownReplies.size());
    assertEquals(
        LabelProtocol.CODE_UNKNOWN_PRINTER,
        parseJson(unknownReplies.get(0)).get("code").getAsString());
  }

  @Test
  public void noLabelPropertiesStartsCleanlyAndRejectsLabelRequests() {
    PropertiesConfiguration emptyConfig = new PropertiesConfiguration();
    service = LabelService.fromConfig(emptyConfig);

    assertTrue(service.profileIds().isEmpty());

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("no-cfg-1", "argox1", "any", 1), replies::add);
    assertEquals(1, replies.size());
    assertEquals(
        LabelProtocol.CODE_UNAUTHORIZED, parseJson(replies.get(0)).get("code").getAsString());
    service.shutdown();

    // With token set but no profiles configured -> UNKNOWN_PRINTER.
    PropertiesConfiguration tokenOnlyConfig = new PropertiesConfiguration();
    tokenOnlyConfig.setProperty("label.token", TEST_TOKEN);
    service = LabelService.fromConfig(tokenOnlyConfig);
    assertTrue(service.profileIds().isEmpty());

    List<String> unknownReplies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("no-prof-1", "argox1", TEST_TOKEN, 1), unknownReplies::add);
    assertEquals(1, unknownReplies.size());
    assertEquals(
        LabelProtocol.CODE_UNKNOWN_PRINTER,
        parseJson(unknownReplies.get(0)).get("code").getAsString());
  }

  @Test
  public void shutdownStopsAllQueuesAndRejectsSubsequentRequests() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 5), profile("argox2", 5)),
            fakeQueueFactory(transport, clock),
            clock);

    assertEquals(2, service.profileIds().size());
    assertFalse(service.isShutdown());

    service.shutdown();
    assertTrue(service.isShutdown());
    assertTrue(service.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("after-stop", "argox1", TEST_TOKEN, 1), replies::add);
    assertEquals(1, replies.size());
    assertEquals(
        LabelProtocol.CODE_INTERNAL, parseJson(replies.get(0)).get("code").getAsString());
    assertEquals(0, transport.writeCount.get());
  }

  @Test
  public void errorFromEncoderDeliversOneInternalReplyReleasesRegistryAndQueueKeepsWorking()
      throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    JobRegistry registry = new JobRegistry(clock);
    FakeTransport transport = new FakeTransport();
    AtomicInteger encodeCalls = new AtomicInteger(0);

    Function<LabelPrinterProfile, LabelJobQueue> flakyEncoderFactory =
        p ->
            new LabelJobQueue(
                p,
                transport,
                job -> {
                  if (encodeCalls.incrementAndGet() == 1) {
                    throw new LinkageError("simulated font/AWT error");
                  }
                  return new LabelJobQueue.EncodedPayload(new byte[] {1, 2, 3}, 1);
                },
                RetryPolicy.noRetry(),
                clock::millis);

    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 10)),
            flakyEncoderFactory,
            registry,
            clock);

    CountDownLatch firstDone = new CountDownLatch(1);
    List<String> firstReplies = new CopyOnWriteArrayList<String>();
    service.handle(
        labelRequestJson("job-err-1", "argox1", TEST_TOKEN, 1),
        r -> {
          firstReplies.add(r);
          firstDone.countDown();
        });

    assertTrue(firstDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, firstReplies.size());
    JsonObject errObj = parseJson(firstReplies.get(0));
    assertEquals("error", errObj.get("status").getAsString());
    assertEquals(LabelProtocol.CODE_INTERNAL, errObj.get("code").getAsString());
    assertEquals("job-err-1", errObj.get("jobId").getAsString());
    assertEquals("registry must have no stuck in-flight entries", 0, registry.inFlightCount());

    // Queue remains healthy and processes the next job cleanly.
    CountDownLatch secondDone = new CountDownLatch(1);
    List<String> secondReplies = new CopyOnWriteArrayList<String>();
    service.handle(
        labelRequestJson("job-ok-after-err", "argox1", TEST_TOKEN, 1),
        r -> {
          secondReplies.add(r);
          secondDone.countDown();
        });
    assertTrue(secondDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, secondReplies.size());
    assertEquals("ok", parseJson(secondReplies.get(0)).get("status").getAsString());
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void constructorCleansUpEarlierQueuesWhenLaterFactoryThrowsError() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    List<LabelJobQueue> createdQueues = new CopyOnWriteArrayList<LabelJobQueue>();

    Function<LabelPrinterProfile, LabelJobQueue> failingSecondFactory =
        p -> {
          if ("argox2".equals(p.id())) {
            throw new LinkageError("boom on second profile");
          }
          LabelJobQueue q =
              new LabelJobQueue(
                  p,
                  transport,
                  new LabelRowPrinter(p),
                  RetryPolicy.noRetry(),
                  clock);
          createdQueues.add(q);
          return q;
        };

    boolean threw = false;
    try {
      new LabelService(
          loadResult(TEST_TOKEN, 40, profile("argox1", 5), profile("argox2", 5)),
          failingSecondFactory,
          clock);
    } catch (LinkageError expected) {
      threw = true;
    }
    assertTrue(threw);
    assertEquals(1, createdQueues.size());
    assertTrue(createdQueues.get(0).isShutdown());
    assertTrue(createdQueues.get(0).awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));
  }

  @Test
  public void disabledServiceRepliesInternalToHandleAndCalibrateWithoutThrowing() {
    service = LabelService.disabled("startup failure");
    assertTrue(service.isDisabled());
    assertTrue(service.profileIds().isEmpty());

    List<String> handleReplies = new CopyOnWriteArrayList<String>();
    service.handle(labelRequestJson("j-dis-1", "argox1", TEST_TOKEN, 1), handleReplies::add);
    assertEquals(1, handleReplies.size());
    assertEquals(
        LabelProtocol.CODE_INTERNAL, parseJson(handleReplies.get(0)).get("code").getAsString());

    List<String> calReplies = new CopyOnWriteArrayList<String>();
    service.calibrate("argox1", calReplies::add);
    assertEquals(1, calReplies.size());
    assertEquals(
        LabelProtocol.CODE_INTERNAL, parseJson(calReplies.get(0)).get("code").getAsString());
  }

  @Test
  public void shutdownNotifiesAttachedInFlightDuplicateWaiters() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    JobRegistry registry = new JobRegistry(clock);
    FakeTransport transport = new FakeTransport();
    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger(0);
    transport.beforeWrite =
        () -> {
          if (calls.incrementAndGet() == 1) {
            firstWriteEntered.countDown();
            try {
              releaseFirstWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };

    service =
        new LabelService(
            loadResult(TEST_TOKEN, 40, profile("argox1", 10)),
            fakeQueueFactory(transport, clock),
            registry,
            clock);

    // Job 1 occupies the consumer inside transport.write().
    CountDownLatch job1Done = new CountDownLatch(1);
    List<String> job1Replies = new CopyOnWriteArrayList<String>();
    service.handle(
        labelRequestJson("job-block", "argox1", TEST_TOKEN, 1),
        r -> {
          job1Replies.add(r);
          job1Done.countDown();
        });
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Job 2 is queued behind Job 1; duplicate 2b attaches as an in-flight waiter.
    String req2 = labelRequestJson("job-queued-dup", "argox1", TEST_TOKEN, 1);
    CountDownLatch bothJob2Replied = new CountDownLatch(2);
    List<String> replies2a = new CopyOnWriteArrayList<String>();
    List<String> replies2b = new CopyOnWriteArrayList<String>();
    service.handle(
        req2,
        r -> {
          replies2a.add(r);
          bothJob2Replied.countDown();
        });
    service.handle(
        req2,
        r -> {
          replies2b.add(r);
          bothJob2Replied.countDown();
        });

    // Shut down while job 1 is in-flight and job 2 (+ duplicate waiter) is queued.
    service.shutdown();
    releaseFirstWrite.countDown();

    assertTrue(job1Done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(
        "both original and duplicate in-flight waiter must receive shutdown reply",
        bothJob2Replied.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(service.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    assertEquals("ok", parseJson(job1Replies.get(0)).get("status").getAsString());
    assertEquals(1, replies2a.size());
    assertEquals(1, replies2b.size());
    assertEquals(replies2a.get(0), replies2b.get(0));
    assertEquals(
        LabelProtocol.CODE_INTERNAL, parseJson(replies2a.get(0)).get("code").getAsString());
    assertEquals(0, registry.inFlightCount());
    assertEquals(1, transport.writeCount.get());
  }
}
