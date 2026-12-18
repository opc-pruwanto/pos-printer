package id.modefashion.printer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.label.LabelJobQueue;
import id.modefashion.printer.label.LabelPrinterProfile;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.LabelRowPrinter;
import id.modefashion.printer.label.LabelService;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.RawPrintTransport;
import id.modefashion.printer.worker.ReceiptWorker;
import id.modefashion.printer.worker.ReceiptWorkerString;
import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.exceptions.WebsocketNotConnectedException;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class PrintServerRoutingTest {

  private static final long TIMEOUT_SECONDS = 5L;

  private static PropertiesConfiguration baseConfig() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("printer.port", 20001);
    config.setProperty("printer.name", "ReceiptPrinter");
    return config;
  }

  @Test
  public void legacyJsonArrayReachesReceiptWorkerAndNeverLabelService() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));
    ReceiptWorker receiptWorker = mock(ReceiptWorker.class);
    doReturn(receiptWorker).when(server).createReceiptWorker(anyList(), eq(config));

    WebSocket conn = mock(WebSocket.class);
    String legacyJson = "[{\"type\":\"text\",\"text\":\"Nasi Goreng\"}]";

    server.onMessage(conn, legacyJson);

    verify(server).createReceiptWorker(anyList(), eq(config));
    verify(receiptWorker).proceed();
    verify(server, never()).createReceiptWorkerString(anyString(), any(PropertiesConfiguration.class));
    verifyNoInteractions(labelService);
  }

  @Test
  public void legacyPlainStringReachesReceiptWorkerStringAndNeverLabelService() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));
    ReceiptWorkerString receiptWorkerString = mock(ReceiptWorkerString.class);
    doReturn(receiptWorkerString).when(server).createReceiptWorkerString(anyString(), eq(config));

    WebSocket conn = mock(WebSocket.class);
    String legacyPlain = "HEADER#LINE 1#LINE 2";

    server.onMessage(conn, legacyPlain);

    verify(server).createReceiptWorkerString(eq(legacyPlain), eq(config));
    verify(receiptWorkerString).proceed();
    verify(server, never()).createReceiptWorker(anyList(), any(PropertiesConfiguration.class));
    verifyNoInteractions(labelService);
  }

  @Test
  public void jsonObjectWithoutVersionOneRoutesToLegacyAndNeverLabelService() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));
    ReceiptWorkerString receiptWorkerString = mock(ReceiptWorkerString.class);
    doReturn(receiptWorkerString).when(server).createReceiptWorkerString(anyString(), eq(config));

    WebSocket conn = mock(WebSocket.class);
    String nonV1Json = "{\"hello\":\"world\"}";

    server.onMessage(conn, nonV1Json);

    verify(server).createReceiptWorkerString(eq(nonV1Json), eq(config));
    verify(receiptWorkerString).proceed();
    verifyNoInteractions(labelService);
  }

  @Test
  @SuppressWarnings("unchecked")
  public void v1LabelMessageRoutesToLabelServiceAndRepliesOnlyToSendingConnection() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));

    WebSocket sender = mock(WebSocket.class);
    WebSocket otherConn = mock(WebSocket.class);
    when(sender.isOpen()).thenReturn(true);
    when(otherConn.isOpen()).thenReturn(true);

    String v1LabelMsg =
        "{\"v\":1,\"type\":\"label\",\"jobId\":\"job-1\",\"printer\":\"argox1\","
            + "\"token\":\"secret\",\"labels\":[{\"itemName\":\"Kopi\",\"unit\":\"1/1\"}]}";

    server.onMessage(sender, v1LabelMsg);

    ArgumentCaptor<LabelProtocol.V1Envelope> envCaptor =
        ArgumentCaptor.forClass(LabelProtocol.V1Envelope.class);
    ArgumentCaptor<Consumer<String>> replyCaptor = ArgumentCaptor.forClass(Consumer.class);
    verify(labelService).handle(envCaptor.capture(), replyCaptor.capture());
    assertTrue(envCaptor.getValue().isV1());
    assertFalse(envCaptor.getValue().isOversize());
    verify(server, never()).createReceiptWorker(anyList(), any(PropertiesConfiguration.class));
    verify(server, never()).createReceiptWorkerString(anyString(), any(PropertiesConfiguration.class));

    String replyJson = LabelProtocol.okReply("job-1", 1, 1, 15L);
    replyCaptor.getValue().accept(replyJson);

    verify(sender).send(replyJson);
    verify(otherConn, never()).send(anyString());
  }

  @Test
  @SuppressWarnings("unchecked")
  public void v1CalibrateMessageRoutesToLabelServiceAndRepliesOnlyToSendingConnection() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));

    WebSocket sender = mock(WebSocket.class);
    when(sender.isOpen()).thenReturn(true);

    String v1CalMsg =
        "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\"cal-1\",\"printer\":\"argox1\",\"token\":\"secret\"}";

    server.onMessage(sender, v1CalMsg);

    ArgumentCaptor<Consumer<String>> replyCaptor = ArgumentCaptor.forClass(Consumer.class);
    verify(labelService).handle(any(LabelProtocol.V1Envelope.class), replyCaptor.capture());

    String replyJson = LabelProtocol.okReply("cal-1", 1, 0, 12L);
    replyCaptor.getValue().accept(replyJson);

    verify(sender).send(replyJson);
  }

  @Test
  public void serverConfiguresDraft6455WithOneMiBMaxFrameSize() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = new PrintServer(config, labelService);

    List<Draft> drafts = server.getDraft();
    assertEquals(1, drafts.size());
    assertTrue(drafts.get(0) instanceof Draft_6455);
    assertEquals(PrintServer.MAX_WEBSOCKET_FRAME_BYTES, ((Draft_6455) drafts.get(0)).getMaxFrameSize());
    assertEquals(1024 * 1024, PrintServer.MAX_WEBSOCKET_FRAME_BYTES);
  }

  @Test
  public void oversizeV1MessageRepliesBadRequestAndNeverReachesReceiptWorkers() throws Exception {
    PropertiesConfiguration config = baseConfig();
    config.setProperty("label.token", "secret");
    LabelService realLabelService = LabelService.fromConfig(config);
    PrintServer server = spy(new PrintServer(config, realLabelService));
    try {
      WebSocket sender = mock(WebSocket.class);
      when(sender.isOpen()).thenReturn(true);

      StringBuilder sb = new StringBuilder(LabelProtocol.MAX_V1_MESSAGE_LENGTH + 512);
      sb.append("{\"v\":1,\"type\":\"label\",\"jobId\":\"huge-1\",\"printer\":\"argox1\",");
      sb.append("\"token\":\"secret\",\"labels\":[{\"itemName\":\"");
      while (sb.length() <= LabelProtocol.MAX_V1_MESSAGE_LENGTH + 128) {
        sb.append('A');
      }
      sb.append("\",\"unit\":\"1/1\"}]}");

      server.onMessage(sender, sb.toString());

      ArgumentCaptor<String> sentCaptor = ArgumentCaptor.forClass(String.class);
      verify(sender).send(sentCaptor.capture());
      JsonObject reply = JsonParser.parseString(sentCaptor.getValue()).getAsJsonObject();
      assertEquals("error", reply.get("status").getAsString());
      assertEquals(LabelProtocol.CODE_BAD_REQUEST, reply.get("code").getAsString());
      verify(server, never()).createReceiptWorker(anyList(), any(PropertiesConfiguration.class));
      verify(server, never()).createReceiptWorkerString(anyString(), any(PropertiesConfiguration.class));
    } finally {
      server.stop();
    }
  }

  @Test
  public void oversizeLegacyReceiptArrayUnderFrameCapStillReachesReceiptWorker() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = spy(new PrintServer(config, labelService));
    ReceiptWorker receiptWorker = mock(ReceiptWorker.class);
    doReturn(receiptWorker).when(server).createReceiptWorker(anyList(), eq(config));

    StringBuilder sb = new StringBuilder(LabelProtocol.MAX_V1_MESSAGE_LENGTH + 1024);
    sb.append("[{\"type\":\"img/png\",\"content\":\"");
    while (sb.length() <= LabelProtocol.MAX_V1_MESSAGE_LENGTH + 256) {
      sb.append('B');
    }
    sb.append("\"}]");

    WebSocket conn = mock(WebSocket.class);
    server.onMessage(conn, sb.toString());

    verify(server).createReceiptWorker(anyList(), eq(config));
    verify(receiptWorker).proceed();
    verifyNoInteractions(labelService);
  }

  @Test
  @SuppressWarnings("unchecked")
  public void closedConnectionOrSendFailureIsIgnoredSafelyOnV1Reply() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    PrintServer server = new PrintServer(config, labelService);

    // Case 1: connection already closed before reply arrives.
    WebSocket closedConn = mock(WebSocket.class);
    when(closedConn.isOpen()).thenReturn(false);

    String msg = "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\"c-closed\",\"printer\":\"argox1\"}";
    server.onMessage(closedConn, msg);

    ArgumentCaptor<Consumer<String>> captor1 = ArgumentCaptor.forClass(Consumer.class);
    verify(labelService).handle(any(LabelProtocol.V1Envelope.class), captor1.capture());
    captor1.getValue().accept(LabelProtocol.okReply("c-closed", 1, 0, 5L));
    verify(closedConn, never()).send(anyString());

    // Case 2: connection closes concurrently during send().
    WebSocket racingConn = mock(WebSocket.class);
    when(racingConn.isOpen()).thenReturn(true);
    doThrow(new WebsocketNotConnectedException()).when(racingConn).send(anyString());
    server.sendTo(racingConn, LabelProtocol.okReply("c-race", 1, 0, 5L));
    verify(racingConn).send(anyString());
  }

  @Test
  public void stopShutsDownAndAwaitsLabelServiceBeforeClosingWebSockets() throws Exception {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    when(labelService.awaitTermination(5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
    PrintServer server = spy(new PrintServer(config, labelService));

    List<String> order = new CopyOnWriteArrayList<String>();
    doAnswer(inv -> { order.add("shutdown"); return null; }).when(labelService).shutdown();
    doAnswer(inv -> { order.add("await"); return true; })
        .when(labelService).awaitTermination(5000L, TimeUnit.MILLISECONDS);
    doAnswer(inv -> { order.add("closeWebSockets"); return null; })
        .when(server).closeWebSockets(5000);

    server.stop(5000);

    assertEquals(java.util.Arrays.asList("shutdown", "await", "closeWebSockets"), order);
  }

  @Test
  public void stopDeliversShutdownRepliesToOpenMockConnectionsBeforeClosing() throws Exception {
    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    AtomicInteger writeCount = new AtomicInteger(0);
    RawPrintTransport blockingTransport =
        bytes -> {
          if (writeCount.incrementAndGet() == 1) {
            firstWriteEntered.countDown();
            try {
              releaseFirstWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };

    LabelPrinterProfile profile = LabelPrinterProfile.defaults("argox1", "ARGOX_RAW");
    Map<String, LabelPrinterProfile> map = new LinkedHashMap<String, LabelPrinterProfile>();
    map.put("argox1", profile);
    LabelPrinterProfile.LoadResult loadResult =
        new LabelPrinterProfile.LoadResult(
            map, Collections.<LabelPrinterProfile.InvalidProfile>emptyList(), "secret", 40);

    LabelService realLabelService =
        spy(
            new LabelService(
                loadResult,
                p ->
                    new LabelJobQueue(
                        p,
                        blockingTransport,
                        new LabelRowPrinter(p),
                        RetryPolicy.noRetry(),
                        Clock.systemUTC()),
                Clock.systemUTC()));
    CountDownLatch shutdownCalled = new CountDownLatch(1);
    doAnswer(
            inv -> {
              inv.callRealMethod();
              shutdownCalled.countDown();
              return null;
            })
        .when(realLabelService)
        .shutdown();

    PrintServer server = spy(new PrintServer(baseConfig(), realLabelService));

    // Mock connections stay open until closeWebSockets() runs — reproducing real WebSocketServer.
    AtomicBoolean connectionsOpen = new AtomicBoolean(true);
    List<String> events = new CopyOnWriteArrayList<String>();
    List<String> conn1Replies = new CopyOnWriteArrayList<String>();
    List<String> conn2Replies = new CopyOnWriteArrayList<String>();

    WebSocket conn1 = mock(WebSocket.class);
    WebSocket conn2 = mock(WebSocket.class);
    when(conn1.isOpen()).thenAnswer(inv -> connectionsOpen.get());
    when(conn2.isOpen()).thenAnswer(inv -> connectionsOpen.get());
    doAnswer(
            inv -> {
              assertTrue("conn1 must still be open when reply sent", connectionsOpen.get());
              conn1Replies.add((String) inv.getArgument(0));
              events.add("reply-1");
              return null;
            })
        .when(conn1)
        .send(anyString());
    doAnswer(
            inv -> {
              assertTrue("conn2 must still be open when shutdown reply sent", connectionsOpen.get());
              conn2Replies.add((String) inv.getArgument(0));
              events.add("reply-2");
              return null;
            })
        .when(conn2)
        .send(anyString());

    doAnswer(
            inv -> {
              connectionsOpen.set(false);
              events.add("close-ws");
              return null;
            })
        .when(server)
        .closeWebSockets(anyInt());

    String job1 =
        "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\"stop-j1\",\"printer\":\"argox1\",\"token\":\"secret\"}";
    String job2 =
        "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\"stop-j2\",\"printer\":\"argox1\",\"token\":\"secret\"}";

    server.onMessage(conn1, job1);
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    server.onMessage(conn2, job2);

    CountDownLatch stopFinished = new CountDownLatch(1);
    AtomicReference<Throwable> stopError = new AtomicReference<Throwable>();
    Thread stopper =
        new Thread(
            () -> {
              try {
                server.stop(5000);
              } catch (Throwable t) {
                stopError.set(t);
              } finally {
                stopFinished.countDown();
              }
            });
    stopper.start();

    // Wait until stop() has initiated labelService.shutdown() before releasing job 1, so job 2 is
    // guaranteed to be drained with INTERNAL while both connections are still open.
    assertTrue(shutdownCalled.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    releaseFirstWrite.countDown();
    assertTrue(stopFinished.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(null, stopError.get());

    assertEquals(1, conn1Replies.size());
    assertEquals("ok", JsonParser.parseString(conn1Replies.get(0)).getAsJsonObject().get("status").getAsString());

    assertEquals(1, conn2Replies.size());
    JsonObject err2 = JsonParser.parseString(conn2Replies.get(0)).getAsJsonObject();
    assertEquals("error", err2.get("status").getAsString());
    assertEquals(LabelProtocol.CODE_INTERNAL, err2.get("code").getAsString());
    assertEquals("stop-j2", err2.get("jobId").getAsString());

    assertEquals(java.util.Arrays.asList("reply-1", "reply-2", "close-ws"), events);
    assertTrue(realLabelService.awaitTermination(0, TimeUnit.MILLISECONDS));
  }

  @Test
  public void startsWithNoLabelKeysConfigured() throws Exception {
    PropertiesConfiguration config = baseConfig();
    PrintServer server = new PrintServer(config);
    try {
      assertTrue(server.getLabelService().profileIds().isEmpty());
    } finally {
      server.stop();
    }
    assertTrue(server.getLabelService().isShutdown());
  }
}
