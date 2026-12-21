package id.modefashion.printer.document;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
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

public class DocumentServiceTest {
  private static final long WAIT_SECONDS = 5L;
  private static final String TOKEN = "test-document-secret";
  private static final String PRINTER = "receipt-printer";

  private DocumentService service;

  @After
  public void tearDown() throws Exception {
    if (service != null) {
      service.shutdown();
      assertTrue(
          "all document queues should terminate promptly after shutdown",
          service.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS));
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
    volatile PrintTransportException failure;
    volatile CountDownLatch writeEntered;
    volatile CountDownLatch releaseWrite;

    @Override
    public void write(byte[] bytes) throws PrintTransportException {
      if (writeEntered != null) {
        writeEntered.countDown();
      }
      if (releaseWrite != null) {
        try {
          releaseWrite.await();
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new PrintTransportException("interrupted");
        }
      }
      Runnable hook = beforeWrite;
      if (hook != null) {
        hook.run();
      }
      writeCount.incrementAndGet();
      if (failure != null) {
        throw failure;
      }
      written.add(bytes.clone());
    }
  }

  private static DocumentPrinterProfile profile(String id, int capacity) {
    return new DocumentPrinterProfile(id, "FAKE_DOC_" + id, capacity);
  }

  private static DocumentPrinterProfile.LoadResult loadResult(
      String token, int maxLines, DocumentPrinterProfile... profiles) {
    Map<String, DocumentPrinterProfile> map = new LinkedHashMap<String, DocumentPrinterProfile>();
    for (DocumentPrinterProfile p : profiles) {
      map.put(p.id(), p);
    }
    return new DocumentPrinterProfile.LoadResult(
        map, Collections.<DocumentPrinterProfile.InvalidProfile>emptyList(), token, maxLines);
  }

  private static Function<DocumentPrinterProfile, DocumentJobQueue> queueFactory(
      final RawPrintTransport transport, final Clock clock, final RetryPolicy retry) {
    return new Function<DocumentPrinterProfile, DocumentJobQueue>() {
      @Override
      public DocumentJobQueue apply(DocumentPrinterProfile p) {
        return new DocumentJobQueue(
            p, transport, new DocumentEscPosEncoder()::encode, retry, clock::millis);
      }
    };
  }

  private static String requestJson(
      String jobId, String printer, String token, String kind, int copies, String... lines) {
    JsonObject req = new JsonObject();
    req.addProperty("v", 1);
    req.addProperty("type", "document");
    req.addProperty("jobId", jobId);
    req.addProperty("printer", printer);
    req.addProperty("token", token);
    JsonObject document = new JsonObject();
    document.addProperty("kind", kind);
    document.addProperty("width", 42);
    JsonArray lineArray = new JsonArray();
    for (int i = 0; i < lines.length; i++) {
      JsonObject line = new JsonObject();
      line.addProperty("text", lines[i]);
      line.addProperty("style", i == 0 ? "large" : "normal");
      lineArray.add(line);
    }
    document.add("lines", lineArray);
    if (copies > 0) {
      document.addProperty("copies", copies);
    }
    req.add("document", document);
    return req.toString();
  }

  private static String simpleRequest(String jobId) {
    return requestJson(
        jobId,
        PRINTER,
        TOKEN,
        "receipt",
        1,
        "      *** COPY / REPRINT ***",
        "Total                            25.000");
  }

  private static JsonObject parseReply(String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }

  @Test
  public void okPathRepliesOnceWithRowsAndZeroLabels() throws Exception {
    MutableClock clock = new MutableClock(1_700_000_000_000L);
    FakeTransport transport = new FakeTransport();
    transport.beforeWrite = () -> clock.advance(Duration.ofMillis(42));
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(1);
    service.handle(
        simpleRequest("job-ok-1"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });

    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, replies.size());
    JsonObject reply = parseReply(replies.get(0));
    assertEquals(1, reply.get("v").getAsInt());
    assertEquals("job-ok-1", reply.get("jobId").getAsString());
    assertEquals("ok", reply.get("status").getAsString());
    assertEquals(2, reply.get("rows").getAsInt());
    assertEquals(0, reply.get("labels").getAsInt());
    assertEquals(42L, reply.get("ms").getAsLong());
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void parseErrorsReplyExactlyOnceWithoutPrinting() throws Exception {
    FakeTransport transport = new FakeTransport();
    MutableClock clock = new MutableClock(1_000L);
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(3);

    // Missing/invalid token -> UNAUTHORIZED with readable jobId.
    service.handle(
        requestJson("job-unauth", PRINTER, "wrong", "receipt", 1, "x"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    // Unknown printer -> UNKNOWN_PRINTER.
    service.handle(
        requestJson("job-unknown", "missing-printer", TOKEN, "receipt", 1, "x"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    // Malformed JSON -> BAD_REQUEST with null jobId.
    service.handle(
        "not-json",
        reply -> {
          replies.add(reply);
          done.countDown();
        });

    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertEquals(3, replies.size());
    assertEquals(0, transport.writeCount.get());
    Map<String, JsonObject> byJob = new LinkedHashMap<String, JsonObject>();
    for (String r : replies) {
      JsonObject obj = parseReply(r);
      String key = obj.get("jobId").isJsonNull() ? "<null>" : obj.get("jobId").getAsString();
      byJob.put(key, obj);
    }
    assertEquals("error", byJob.get("job-unauth").get("status").getAsString());
    assertEquals(
        DocumentProtocol.CODE_UNAUTHORIZED, byJob.get("job-unauth").get("code").getAsString());
    assertEquals("error", byJob.get("job-unknown").get("status").getAsString());
    assertEquals(
        DocumentProtocol.CODE_UNKNOWN_PRINTER, byJob.get("job-unknown").get("code").getAsString());
    assertEquals("error", byJob.get("<null>").get("status").getAsString());
    assertEquals(
        DocumentProtocol.CODE_BAD_REQUEST, byJob.get("<null>").get("code").getAsString());
  }

  @Test
  public void disabledServiceRepliesInternal() throws Exception {
    service = DocumentService.disabled("disabled for test");
    assertTrue(service.isDisabled());
    assertTrue(service.profileIds().isEmpty());

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(simpleRequest("job-disabled"), replies::add);

    assertEquals(1, replies.size());
    JsonObject reply = parseReply(replies.get(0));
    assertEquals("error", reply.get("status").getAsString());
    assertEquals(DocumentProtocol.CODE_INTERNAL, reply.get("code").getAsString());
    assertEquals("disabled for test", reply.get("message").getAsString());
    assertTrue(reply.get("jobId").isJsonNull());
  }

  @Test
  public void fromConfigOrDisabledCatchesStartupFailure() throws Exception {
    service = DocumentService.fromConfigOrDisabled(null);
    assertTrue(service.isDisabled());
    assertFalse(service.isShutdown());

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(simpleRequest("job-startup-fail"), replies::add);
    assertEquals(1, replies.size());
    assertEquals(
        DocumentProtocol.CODE_INTERNAL,
        parseReply(replies.get(0)).get("code").getAsString());
  }

  @Test
  public void fromConfigWithNoDocumentProfilesRemainsEnabledForProtocolErrors() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("label.token", TOKEN);
    service = DocumentService.fromConfig(config);
    assertFalse(service.isDisabled());
    assertTrue(service.profileIds().isEmpty());

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(simpleRequest("job-no-profiles"), replies::add);
    assertEquals(1, replies.size());
    JsonObject reply = parseReply(replies.get(0));
    assertEquals(DocumentProtocol.CODE_UNKNOWN_PRINTER, reply.get("code").getAsString());
  }

  @Test
  public void queueFullMapsToQueueFullReply() throws Exception {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    transport.writeEntered = new CountDownLatch(1);
    transport.releaseWrite = new CountDownLatch(1);
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 1)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(3);
    service.handle(
        simpleRequest("job-q-1"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    assertTrue(transport.writeEntered.await(WAIT_SECONDS, TimeUnit.SECONDS));
    service.handle(
        simpleRequest("job-q-2"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    service.handle(
        simpleRequest("job-q-3"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    transport.releaseWrite.countDown();

    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    Map<String, JsonObject> byJob = new LinkedHashMap<String, JsonObject>();
    for (String r : replies) {
      JsonObject obj = parseReply(r);
      byJob.put(obj.get("jobId").getAsString(), obj);
    }
    assertEquals("ok", byJob.get("job-q-1").get("status").getAsString());
    assertEquals("ok", byJob.get("job-q-2").get("status").getAsString());
    assertEquals("error", byJob.get("job-q-3").get("status").getAsString());
    assertEquals(DocumentProtocol.CODE_QUEUE_FULL, byJob.get("job-q-3").get("code").getAsString());
    assertEquals(2, transport.writeCount.get());
  }

  @Test
  public void writeFailureMapsToPrintFailedReply() throws Exception {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    transport.failure =
        new PrintTransportException(PrintTransportException.Kind.WRITE_FAILED, "spooler rejected");
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(1);
    service.handle(
        simpleRequest("job-write-fail"),
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    JsonObject reply = parseReply(replies.get(0));
    assertEquals("error", reply.get("status").getAsString());
    assertEquals(DocumentProtocol.CODE_PRINT_FAILED, reply.get("code").getAsString());
    assertEquals("spooler rejected", reply.get("message").getAsString());
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void cachedDuplicateJobIdReturnsSameReplyWithoutSecondPrint() throws Exception {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch first = new CountDownLatch(1);
    service.handle(
        simpleRequest("job-dup-cached"),
        reply -> {
          replies.add(reply);
          first.countDown();
        });
    assertTrue(first.await(WAIT_SECONDS, TimeUnit.SECONDS));

    CountDownLatch second = new CountDownLatch(1);
    service.handle(
        simpleRequest("job-dup-cached"),
        reply -> {
          replies.add(reply);
          second.countDown();
        });
    assertTrue(second.await(WAIT_SECONDS, TimeUnit.SECONDS));

    assertEquals(2, replies.size());
    assertEquals(replies.get(0), replies.get(1));
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void inFlightDuplicateJobIdAttachesToOriginalJob() throws Exception {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    transport.writeEntered = new CountDownLatch(1);
    transport.releaseWrite = new CountDownLatch(1);
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch both = new CountDownLatch(2);
    service.handle(
        simpleRequest("job-dup-inflight"),
        reply -> {
          replies.add(reply);
          both.countDown();
        });
    assertTrue(transport.writeEntered.await(WAIT_SECONDS, TimeUnit.SECONDS));
    service.handle(
        simpleRequest("job-dup-inflight"),
        reply -> {
          replies.add(reply);
          both.countDown();
        });
    transport.releaseWrite.countDown();

    assertTrue(both.await(WAIT_SECONDS, TimeUnit.SECONDS));
    assertEquals(2, replies.size());
    assertEquals(replies.get(0), replies.get(1));
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void handleEnvelopeUsesPreInspectedV1Envelope() throws Exception {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);

    LabelProtocol.V1Envelope envelope =
        LabelProtocol.inspectV1(requestJson("job-envelope", PRINTER, TOKEN, "ticket", 2, "Kitchen"));
    assertTrue(envelope.isV1());
    assertTrue(DocumentProtocol.isDocumentEnvelope(envelope));

    List<String> replies = new CopyOnWriteArrayList<String>();
    CountDownLatch done = new CountDownLatch(1);
    service.handle(
        envelope,
        reply -> {
          replies.add(reply);
          done.countDown();
        });
    assertTrue(done.await(WAIT_SECONDS, TimeUnit.SECONDS));
    JsonObject reply = parseReply(replies.get(0));
    assertEquals("ok", reply.get("status").getAsString());
    assertEquals(2, reply.get("rows").getAsInt());
    assertEquals(1, transport.writeCount.get());
  }

  @Test
  public void handleAfterShutdownRepliesInternal() {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);
    service.shutdown();

    List<String> replies = new CopyOnWriteArrayList<String>();
    service.handle(simpleRequest("job-shutdown"), replies::add);
    assertEquals(1, replies.size());
    JsonObject reply = parseReply(replies.get(0));
    assertEquals("error", reply.get("status").getAsString());
    assertEquals(DocumentProtocol.CODE_INTERNAL, reply.get("code").getAsString());
    assertEquals("Document service is shutting down", reply.get("message").getAsString());
    assertEquals(0, transport.writeCount.get());
  }

  @Test
  public void toStringNeverExposesTokenOrReceiptText() {
    MutableClock clock = new MutableClock(1_000L);
    FakeTransport transport = new FakeTransport();
    service =
        new DocumentService(
            loadResult(TOKEN, 500, profile(PRINTER, 10)),
            queueFactory(transport, clock, RetryPolicy.noRetry()),
            clock);
    assertTrue(service.toString().contains(PRINTER));
    assertFalse(service.toString().contains(TOKEN));
    assertFalse(service.toString().contains("Total"));
    assertFalse(service.loadResult().toString().contains(TOKEN));
  }
}
