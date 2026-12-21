package id.modefashion.printer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import id.modefashion.printer.document.DocumentProtocol;
import id.modefashion.printer.document.DocumentService;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.LabelService;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.java_websocket.WebSocket;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class PrintServerDocumentRoutingTest {

  private static PropertiesConfiguration baseConfig() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("printer.port", 20001);
    config.setProperty("printer.name", "ReceiptPrinter");
    return config;
  }

  private static String documentRequest(String type) {
    return "{\"v\":1,\"type\":\"" + type + "\",\"jobId\":\"doc-route-1\",\"printer\":\"receipt-printer\","
        + "\"token\":\"secret\",\"document\":{\"kind\":\"receipt\",\"width\":42,"
        + "\"lines\":[{\"text\":\"*** COPY / REPRINT ***\",\"style\":\"large\"},"
        + "{\"text\":\"Total 25.000\"}],\"copies\":1}}";
  }

  @Test
  @SuppressWarnings("unchecked")
  public void v1DocumentMessageRoutesToDocumentServiceNotLabelOrLegacy() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    DocumentService documentService = mock(DocumentService.class);
    PrintServer server = spy(new PrintServer(config, labelService, documentService));

    WebSocket sender = mock(WebSocket.class);
    WebSocket otherConn = mock(WebSocket.class);
    when(sender.isOpen()).thenReturn(true);
    when(otherConn.isOpen()).thenReturn(true);

    server.onMessage(sender, documentRequest("document"));

    ArgumentCaptor<LabelProtocol.V1Envelope> envCaptor =
        ArgumentCaptor.forClass(LabelProtocol.V1Envelope.class);
    ArgumentCaptor<Consumer<String>> replyCaptor = ArgumentCaptor.forClass(Consumer.class);
    verify(documentService).handle(envCaptor.capture(), replyCaptor.capture());
    assertTrue(envCaptor.getValue().isV1());
    assertTrue(DocumentProtocol.isDocumentEnvelope(envCaptor.getValue()));
    verifyNoInteractions(labelService);
    verify(server, never()).createReceiptWorker(anyList(), any(PropertiesConfiguration.class));
    verify(server, never()).createReceiptWorkerString(anyString(), any(PropertiesConfiguration.class));

    String replyJson = DocumentProtocol.okReply("doc-route-1", 2, 17L);
    replyCaptor.getValue().accept(replyJson);

    verify(sender).send(replyJson);
    verify(otherConn, never()).send(anyString());
  }

  @Test
  @SuppressWarnings("unchecked")
  public void v1LabelAndCalibrateStillRouteToLabelServiceNotDocumentService() {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    DocumentService documentService = mock(DocumentService.class);
    PrintServer server = spy(new PrintServer(config, labelService, documentService));

    WebSocket conn = mock(WebSocket.class);
    String labelMsg =
        "{\"v\":1,\"type\":\"label\",\"jobId\":\"lbl-1\",\"printer\":\"argox1\","
            + "\"token\":\"secret\",\"labels\":[{\"itemName\":\"Kopi\",\"unit\":\"1/1\"}]}";
    String calibrateMsg =
        "{\"v\":1,\"type\":\"calibrate\",\"jobId\":\"cal-1\",\"printer\":\"argox1\","
            + "\"token\":\"secret\"}";

    server.onMessage(conn, labelMsg);
    server.onMessage(conn, calibrateMsg);

    ArgumentCaptor<Consumer<String>> replyCaptor = ArgumentCaptor.forClass(Consumer.class);
    verify(labelService, times(2))
        .handle(any(LabelProtocol.V1Envelope.class), replyCaptor.capture());
    verifyNoInteractions(documentService);
    verify(server, never()).createReceiptWorker(anyList(), any(PropertiesConfiguration.class));
    verify(server, never()).createReceiptWorkerString(anyString(), any(PropertiesConfiguration.class));
  }

  @Test
  public void stopShutsDownAndAwaitsDocumentServiceAlongsideLabelBeforeClosingSockets()
      throws Exception {
    PropertiesConfiguration config = baseConfig();
    LabelService labelService = mock(LabelService.class);
    DocumentService documentService = mock(DocumentService.class);
    when(labelService.awaitTermination(5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
    when(documentService.awaitTermination(5000L, TimeUnit.MILLISECONDS)).thenReturn(true);
    PrintServer server = spy(new PrintServer(config, labelService, documentService));

    List<String> order = new CopyOnWriteArrayList<String>();
    doAnswer(inv -> { order.add("label-shutdown"); return null; })
        .when(labelService).shutdown();
    doAnswer(inv -> { order.add("label-await"); return true; })
        .when(labelService).awaitTermination(5000L, TimeUnit.MILLISECONDS);
    doAnswer(inv -> { order.add("document-shutdown"); return null; })
        .when(documentService).shutdown();
    doAnswer(inv -> { order.add("document-await"); return true; })
        .when(documentService).awaitTermination(5000L, TimeUnit.MILLISECONDS);
    doAnswer(inv -> { order.add("close"); return null; })
        .when(server).closeWebSockets(5000);

    server.stop(5000);

    assertEquals(
        java.util.Arrays.asList(
            "label-shutdown", "document-shutdown", "label-await", "document-await", "close"),
        order);
  }

  @Test
  public void documentServiceIsExposedAndDefaultsFromConfig() throws Exception {
    PropertiesConfiguration config = baseConfig();
    config.setProperty("label.token", "secret");
    config.setProperty("document.printers", "receipt-printer");
    config.setProperty("document.receipt-printer.queue", "FAKE_QUEUE");
    PrintServer server = new PrintServer(config);
    try {
      assertEquals("receipt-printer", server.getDocumentService().profileIds().iterator().next());
      assertTrue(server.getDocumentService().loadResult().hasToken());
    } finally {
      server.stop();
    }
    assertTrue(server.getDocumentService().isShutdown());
  }
}
