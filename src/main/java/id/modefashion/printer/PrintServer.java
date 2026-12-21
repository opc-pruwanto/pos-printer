package id.modefashion.printer;

import java.lang.reflect.Type;
import java.net.InetSocketAddress;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.commons.configuration.PropertiesConfiguration;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.extensions.IExtension;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import id.modefashion.printer.document.DocumentProtocol;
import id.modefashion.printer.document.DocumentService;
import id.modefashion.printer.dto.ReceiptLineData;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.LabelService;
import id.modefashion.printer.worker.ReceiptWorker;
import id.modefashion.printer.worker.ReceiptWorkerString;

public class PrintServer extends WebSocketServer {
  /**
   * Server-wide WebSocket frame cap (1 MiB). Legacy receipts are either plain text or JSON arrays
   * of {@link ReceiptLineData} (typically 2-10 KiB; even with a base64 {@code img/png} logo entry,
   * well under 256 KiB), so 1 MiB leaves generous headroom for legacy clients while preventing
   * unauthenticated LAN frames from exhausting JVM heap. Protocol v1 requests additionally enforce
   * a tighter {@link LabelProtocol#MAX_V1_MESSAGE_LENGTH} (64 KiB) cap before JSON DOM parsing.
   */
  public static final int MAX_WEBSOCKET_FRAME_BYTES = 1024 * 1024;

  /** Default bounded wait (10 s) for in-flight/queued protocol jobs to settle during shutdown. */
  public static final long DEFAULT_LABEL_SHUTDOWN_WAIT_MS = 10_000L;

  private Set<WebSocket> connections;
  private PropertiesConfiguration config;
  private final LabelService labelService;
  private final DocumentService documentService;
  private static final Logger logger = LoggerFactory.getLogger(PrintServer.class);

  public PrintServer(PropertiesConfiguration config) {
    this(
        config,
        LabelService.fromConfigOrDisabled(config),
        DocumentService.fromConfigOrDisabled(config));
  }

  public PrintServer(PropertiesConfiguration config, LabelService labelService) {
    this(config, labelService, DocumentService.fromConfigOrDisabled(config));
  }

  public PrintServer(
      PropertiesConfiguration config, LabelService labelService, DocumentService documentService) {
    super(
        new InetSocketAddress(config.getInt("printer.port")),
        Collections.<Draft>singletonList(
            new Draft_6455(Collections.<IExtension>emptyList(), MAX_WEBSOCKET_FRAME_BYTES)));
    if (labelService == null) {
      throw new IllegalArgumentException("labelService must not be null");
    }
    if (documentService == null) {
      throw new IllegalArgumentException("documentService must not be null");
    }
    connections = Collections.synchronizedSet(new HashSet<WebSocket>());
    this.config = config;
    this.labelService = labelService;
    this.documentService = documentService;
  }

  public LabelService getLabelService() {
    return labelService;
  }

  public DocumentService getDocumentService() {
    return documentService;
  }

  @Override
  public void onOpen(WebSocket conn, ClientHandshake handshake) {
    logger.info("Connection open");
  }

  @Override
  public void onClose(WebSocket conn, int code, String reason, boolean remote) {
    logger.info("Connection close");
  }

  @Override
  public void onMessage(WebSocket conn, String message) {
    logger.info("Received message");
    LabelProtocol.V1Envelope envelope = LabelProtocol.inspectV1(message);
    if (envelope.isV1()) {
      if (DocumentProtocol.isDocumentEnvelope(envelope)) {
        documentService.handle(envelope, reply -> sendTo(conn, reply));
      } else {
        labelService.handle(envelope, reply -> sendTo(conn, reply));
      }
      return;
    }
    Type listType = new TypeToken<List<ReceiptLineData>>() {
    }.getType();
    if (message.contains("type")) {
      List<ReceiptLineData> data = new Gson().fromJson(message, listType);
      ReceiptWorker worker = createReceiptWorker(data, this.config);
      worker.proceed();
    } else {
      String dataString = message;
      ReceiptWorkerString worker = createReceiptWorkerString(dataString, this.config);
      worker.proceed();
    }
    sendResponse("Success");
  }

  ReceiptWorker createReceiptWorker(List<ReceiptLineData> data, PropertiesConfiguration config) {
    return new ReceiptWorker(data, config);
  }

  ReceiptWorkerString createReceiptWorkerString(String data, PropertiesConfiguration config) {
    return new ReceiptWorkerString(data, config);
  }

  void sendTo(WebSocket conn, String reply) {
    if (conn == null || !conn.isOpen()) {
      logger.debug("Ignoring protocol reply because WebSocket connection is closed");
      return;
    }
    try {
      conn.send(reply);
    } catch (RuntimeException e) {
      logger.debug("Failed to send protocol reply to WebSocket connection: {}", e.getMessage());
    }
  }

  private void sendResponse(String message) {
    for (WebSocket conn : connections) {
      conn.send(message);
    }
  }

  @Override
  public void stop(int timeout) throws InterruptedException {
    long waitMs = (timeout > 0) ? timeout : DEFAULT_LABEL_SHUTDOWN_WAIT_MS;
    try {
      labelService.shutdown();
      documentService.shutdown();
      if (!labelService.awaitTermination(waitMs, TimeUnit.MILLISECONDS)) {
        logger.warn(
            "Timed out after {} ms waiting for label queues to terminate before closing WebSockets",
            waitMs);
      }
      if (!documentService.awaitTermination(waitMs, TimeUnit.MILLISECONDS)) {
        logger.warn(
            "Timed out after {} ms waiting for document queues to terminate before closing WebSockets",
            waitMs);
      }
    } finally {
      closeWebSockets(timeout);
    }
  }

  void closeWebSockets(int timeout) throws InterruptedException {
    super.stop(timeout);
  }

  @Override
  public void onError(WebSocket conn, Exception ex) {
    logger.error(ex.getMessage(), ex);
  }

  @Override
  public void onStart() {
    logger.info("Websocket onStart...");
  }
}
