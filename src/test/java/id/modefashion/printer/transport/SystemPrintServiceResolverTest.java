package id.modefashion.printer.transport;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Optional;
import javax.print.PrintService;
import org.junit.Test;

public class SystemPrintServiceResolverTest {

  @Test
  public void findsServiceByExactName() {
    PrintService other = mock(PrintService.class);
    PrintService argox = mock(PrintService.class);
    when(other.getName()).thenReturn("EPSON_TM82");
    when(argox.getName()).thenReturn("ARGOX_RAW");

    SystemPrintServiceResolver resolver = new SystemPrintServiceResolver(
        () -> new PrintService[] { other, argox });

    Optional<PrintService> found = resolver.findByName("ARGOX_RAW");
    assertTrue(found.isPresent());
    assertEquals(argox, found.get());
  }

  @Test
  public void returnsEmptyForUnknownOrPartialName_noFallback() {
    PrintService other = mock(PrintService.class);
    when(other.getName()).thenReturn("ARGOX_RAW_2");

    SystemPrintServiceResolver resolver = new SystemPrintServiceResolver(
        () -> new PrintService[] { other });

    assertFalse(resolver.findByName("ARGOX_RAW").isPresent());
    assertFalse(resolver.findByName("argox_raw_2").isPresent());
    assertFalse(resolver.findByName(null).isPresent());
  }
}
