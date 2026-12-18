package id.modefashion.printer.transport;

import java.io.IOException;
import java.util.Optional;
import javax.print.AttributeException;
import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.FlavorException;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.SimpleDoc;
import javax.print.URIException;
import javax.print.attribute.HashPrintRequestAttributeSet;
import javax.print.attribute.PrintRequestAttributeSet;
import javax.print.attribute.PrintServiceAttribute;
import javax.print.attribute.standard.PrinterIsAcceptingJobs;
import javax.print.attribute.standard.PrinterState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Sends a byte[] verbatim to a named OS print queue via
 * javax.print/DocFlavor.BYTE_ARRAY.AUTOSENSE, bypassing any AWT/Graphics2D
 * rasterization. The queue itself must be configured OS-side as a raw
 * passthrough (a CUPS raw queue on Linux/macOS; a Generic/Text-Only driver on
 * a RAW-datatype port on Windows) for the bytes to reach the device
 * untranslated.
 *
 * <p><b>Failure classification:</b> throws {@link PrintTransportException} with a typed
 * {@link PrintTransportException.Kind}:
 * <ul>
 *   <li>{@link PrintTransportException.Kind#QUEUE_NOT_FOUND} when exact-name lookup finds no
 *       matching OS print service (before or after a failed print).</li>
 *   <li>{@link PrintTransportException.Kind#WRITE_FAILED} when {@code javax.print} signals a
 *       deterministic format/attribute/URI rejection ({@link FlavorException},
 *       {@link AttributeException}, {@link URIException}) where retrying identical input cannot
 *       succeed.</li>
 *   <li>{@link PrintTransportException.Kind#UNAVAILABLE} when {@link PrinterIsAcceptingJobs} is
 *       {@code NOT_ACCEPTING_JOBS}, {@link PrinterState} is {@code STOPPED}, the cause chain
 *       contains an {@link IOException}, or an unclassified {@link PrintException} is raised during
 *       spooling. On Windows ({@code Win32PrintJob}) and CUPS ({@code UnixPrintJob}), transient
 *       spooler, USB, and connection errors surface as generic {@link PrintException}s with
 *       OS-localized text and no structured status code; defaulting unclassified spooler failures
 *       to {@code UNAVAILABLE} allows bounded, cheap, safe retries without brittle message string
 *       matching.</li>
 * </ul>
 */
public class JavaxRawPrintTransport implements RawPrintTransport {

  private static final Logger logger = LoggerFactory.getLogger(JavaxRawPrintTransport.class);
  private static final int MAX_CAUSE_DEPTH = 10;

  private final String queueName;
  private final PrintServiceResolver resolver;

  public JavaxRawPrintTransport(String queueName) {
    this(queueName, new SystemPrintServiceResolver());
  }

  JavaxRawPrintTransport(String queueName, PrintServiceResolver resolver) {
    this.queueName = queueName;
    this.resolver = resolver;
  }

  @Override
  public void write(byte[] data) throws PrintTransportException {
    Optional<PrintService> service = resolver.findByName(queueName);
    if (!service.isPresent()) {
      throw new PrintTransportException(
          PrintTransportException.Kind.QUEUE_NOT_FOUND,
          "Raw print queue not found: '" + queueName + "'. Not falling back to another printer.");
    }

    PrintService printService = service.get();
    if (tryGetAttribute(printService, PrinterIsAcceptingJobs.class)
        == PrinterIsAcceptingJobs.NOT_ACCEPTING_JOBS) {
      throw new PrintTransportException(
          PrintTransportException.Kind.UNAVAILABLE,
          "Raw print queue '" + queueName + "' is not accepting jobs.");
    }

    Doc doc = new SimpleDoc(data, DocFlavor.BYTE_ARRAY.AUTOSENSE, null);
    DocPrintJob job = printService.createPrintJob();
    PrintRequestAttributeSet attrs = new HashPrintRequestAttributeSet();
    try {
      job.print(doc, attrs);
      logger.info("Wrote {} raw bytes to queue '{}'", data.length, queueName);
    } catch (PrintException e) {
      PrintTransportException.Kind kind = classifyPrintException(printService, e);
      throw new PrintTransportException(
          kind, "Failed writing to raw print queue '" + queueName + "'", e);
    }
  }

  private PrintTransportException.Kind classifyPrintException(
      PrintService printService, PrintException ex) {
    if (ex instanceof FlavorException
        || ex instanceof AttributeException
        || ex instanceof URIException) {
      return PrintTransportException.Kind.WRITE_FAILED;
    }

    if (!resolver.findByName(queueName).isPresent()) {
      return PrintTransportException.Kind.QUEUE_NOT_FOUND;
    }

    if (tryGetAttribute(printService, PrinterIsAcceptingJobs.class)
            == PrinterIsAcceptingJobs.NOT_ACCEPTING_JOBS
        || tryGetAttribute(printService, PrinterState.class) == PrinterState.STOPPED) {
      return PrintTransportException.Kind.UNAVAILABLE;
    }

    if (hasIoExceptionCause(ex)) {
      return PrintTransportException.Kind.UNAVAILABLE;
    }

    // Generic PrintException from Win32PrintJob / UnixPrintJob without structured status:
    // default to UNAVAILABLE so transient spooler/USB/CUPS errors receive bounded retries.
    return PrintTransportException.Kind.UNAVAILABLE;
  }

  private static <T extends PrintServiceAttribute> T tryGetAttribute(
      PrintService service, Class<T> category) {
    try {
      return service.getAttribute(category);
    } catch (RuntimeException e) {
      return null;
    }
  }

  private static boolean hasIoExceptionCause(Throwable ex) {
    Throwable current = ex;
    int depth = 0;
    while (current != null && depth < MAX_CAUSE_DEPTH) {
      if (current instanceof IOException) {
        return true;
      }
      current = current.getCause();
      depth++;
    }
    return false;
  }
}
