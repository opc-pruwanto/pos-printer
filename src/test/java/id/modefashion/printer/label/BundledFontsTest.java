package id.modefashion.printer.label;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.awt.Font;
import java.awt.FontFormatException;
import org.junit.Test;

public class BundledFontsTest {

  @Test
  public void loadsRegularAndBoldFontsLazilyAndCachesInstances() {
    Font regular1 = BundledFonts.regular();
    Font regular2 = BundledFonts.regular();
    Font bold1 = BundledFonts.bold();
    Font bold2 = BundledFonts.bold();

    assertNotNull(regular1);
    assertNotNull(bold1);
    assertSame(regular1, regular2);
    assertSame(bold1, bold2);
  }

  @Test
  public void missingResourceThrowsFontLoadExceptionRepeatedlyWithoutPoisoningClass() {
    BundledFonts.FontLoadException first =
        assertThrows(
            BundledFonts.FontLoadException.class,
            () -> BundledFonts.loadFontResource("/fonts/does-not-exist.ttf"));
    assertTrue(first.getMessage().contains("not found"));

    // Calling again still raises FontLoadException (not NoClassDefFoundError /
    // ExceptionInInitializerError).
    BundledFonts.FontLoadException second =
        assertThrows(
            BundledFonts.FontLoadException.class,
            () -> BundledFonts.loadFontResource("/fonts/does-not-exist.ttf"));
    assertTrue(second.getMessage().contains("not found"));
  }

  @Test
  public void invalidFontResourceThrowsFontLoadExceptionWithFontFormatCause() {
    BundledFonts.FontLoadException ex =
        assertThrows(
            BundledFonts.FontLoadException.class,
            () -> BundledFonts.loadFontResource("/fonts/LICENSE"));
    assertNotNull(ex.getCause());
    assertTrue(ex.getCause() instanceof FontFormatException);
  }
}
