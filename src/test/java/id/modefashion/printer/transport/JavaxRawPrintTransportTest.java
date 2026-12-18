package id.modefashion.printer.transport;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Optional;
import javax.print.AttributeException;
import javax.print.Doc;
import javax.print.DocFlavor;
import javax.print.DocPrintJob;
import javax.print.FlavorException;
import javax.print.PrintException;
import javax.print.PrintService;
import javax.print.attribute.Attribute;
import javax.print.attribute.standard.PrinterIsAcceptingJobs;
import javax.print.attribute.standard.PrinterState;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

public class JavaxRawPrintTransportTest {

  private static final class TestFlavorPrintException extends PrintException
      implements FlavorException {
    TestFlavorPrintException(String msg) {
      super(msg);
    }

    @Override
    public DocFlavor[] getUnsupportedFlavors() {
      return new DocFlavor[] {DocFlavor.BYTE_ARRAY.AUTOSENSE};
    }
  }

  private static final class TestAttributePrintException extends PrintException
      implements AttributeException {
    TestAttributePrintException(String msg) {
      super(msg);
    }

    @Override
    public Class<?>[] getUnsupportedAttributes() {
      return new Class<?>[0];
    }

    @Override
    public Attribute[] getUnsupportedValues() {
      return new Attribute[0];
    }
  }

  @Test
  public void throwsQueueNotFoundWhenQueueMissing_noFallback() {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    when(resolver.findByName("missing-queue")).thenReturn(Optional.empty());
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("missing-queue", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("hello".getBytes()));

    assertEquals(PrintTransportException.Kind.QUEUE_NOT_FOUND, ex.getKind());
    assertTrue(ex.isUnavailable());
    assertTrue(ex.getMessage().contains("missing-queue"));
    verify(resolver).findByName("missing-queue");
  }

  @Test
  public void throwsQueueNotFoundWhenSystemResolverCannotFindQueue_noDefaultFallback() {
    PrintService otherService = mock(PrintService.class);
    when(otherService.getName()).thenReturn("OTHER_DEFAULT_PRINTER");
    SystemPrintServiceResolver resolver =
        new SystemPrintServiceResolver(() -> new PrintService[] {otherService});
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("ARGOX_RAW", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("hello".getBytes()));

    assertEquals(PrintTransportException.Kind.QUEUE_NOT_FOUND, ex.getKind());
    assertTrue(ex.isUnavailable());
    assertTrue(ex.getMessage().contains("ARGOX_RAW"));
    verify(otherService, never()).createPrintJob();
  }

  @Test
  public void throwsUnavailableWithoutPrintingWhenServiceNotAcceptingJobs() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    when(resolver.findByName("argox-raw")).thenReturn(Optional.of(service));
    when(service.getAttribute(PrinterIsAcceptingJobs.class))
        .thenReturn(PrinterIsAcceptingJobs.NOT_ACCEPTING_JOBS);
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("argox-raw", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("hello".getBytes()));

    assertEquals(PrintTransportException.Kind.UNAVAILABLE, ex.getKind());
    assertTrue(ex.isUnavailable());
    verify(service, never()).createPrintJob();
  }

  @Test
  public void writesExactBytesToResolvedQueue() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    DocPrintJob job = mock(DocPrintJob.class);
    when(resolver.findByName("escp-queue")).thenReturn(Optional.of(service));
    when(service.createPrintJob()).thenReturn(job);
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("escp-queue", resolver);
    byte[] payload = "ESC/P PAYLOAD\r\n\f".getBytes("US-ASCII");

    transport.write(payload);

    ArgumentCaptor<Doc> docCaptor = ArgumentCaptor.forClass(Doc.class);
    verify(job).print(docCaptor.capture(), any());
    assertArrayEquals(payload, (byte[]) docCaptor.getValue().getPrintData());
  }

  @Test
  public void wrapsGenericSpoolerPrintExceptionAsUnavailable() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    DocPrintJob job = mock(DocPrintJob.class);
    when(resolver.findByName("escp-queue")).thenReturn(Optional.of(service));
    when(service.createPrintJob()).thenReturn(job);
    // Typical Windows Win32PrintJob message containing none of the old hardcoded substrings.
    doThrow(new PrintException("Printer could not start doc.")).when(job).print(any(), any());
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("escp-queue", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("x".getBytes()));

    assertEquals(PrintTransportException.Kind.UNAVAILABLE, ex.getKind());
    assertTrue(ex.isUnavailable());
    assertEquals(PrintException.class, ex.getCause().getClass());
  }

  @Test
  public void classifiesQueueDisappearedDuringPrintAsQueueNotFound() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    DocPrintJob job = mock(DocPrintJob.class);
    when(resolver.findByName("argox-usb"))
        .thenReturn(Optional.of(service))
        .thenReturn(Optional.empty());
    when(service.createPrintJob()).thenReturn(job);
    doThrow(new PrintException("Invalid print service.")).when(job).print(any(), any());
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("argox-usb", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("x".getBytes()));

    assertEquals(PrintTransportException.Kind.QUEUE_NOT_FOUND, ex.getKind());
    assertTrue(ex.isUnavailable());
  }

  @Test
  public void classifiesStoppedStateAndIoCauseAsUnavailable() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    DocPrintJob job = mock(DocPrintJob.class);
    when(resolver.findByName("argox-raw")).thenReturn(Optional.of(service));
    when(service.createPrintJob()).thenReturn(job);
    when(service.getAttribute(PrinterState.class)).thenReturn(PrinterState.STOPPED);
    doThrow(new PrintException(new IOException("Connection refused"))).when(job).print(any(), any());
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("argox-raw", resolver);

    PrintTransportException ex =
        assertThrows(PrintTransportException.class, () -> transport.write("x".getBytes()));

    assertEquals(PrintTransportException.Kind.UNAVAILABLE, ex.getKind());
    assertTrue(ex.isUnavailable());
  }

  @Test
  public void classifiesFlavorAndAttributeExceptionsAsWriteFailed() throws Exception {
    PrintServiceResolver resolver = mock(PrintServiceResolver.class);
    PrintService service = mock(PrintService.class);
    DocPrintJob job = mock(DocPrintJob.class);
    when(resolver.findByName("ARGOX_OFFLINE_BACKUP")).thenReturn(Optional.of(service));
    when(service.createPrintJob()).thenReturn(job);
    doThrow(new TestFlavorPrintException("AUTOSENSE unsupported")).when(job).print(any(), any());
    JavaxRawPrintTransport transport = new JavaxRawPrintTransport("ARGOX_OFFLINE_BACKUP", resolver);

    PrintTransportException flavorEx =
        assertThrows(PrintTransportException.class, () -> transport.write("x".getBytes()));
    assertEquals(PrintTransportException.Kind.WRITE_FAILED, flavorEx.getKind());
    assertFalse(flavorEx.isUnavailable());

    doThrow(new TestAttributePrintException("bad attribute")).when(job).print(any(), any());
    PrintTransportException attrEx =
        assertThrows(PrintTransportException.class, () -> transport.write("x".getBytes()));
    assertEquals(PrintTransportException.Kind.WRITE_FAILED, attrEx.getKind());
    assertFalse(attrEx.isUnavailable());
  }
}
