package id.modefashion.printer.document;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Properties;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.junit.Test;

public class DocumentPrinterProfileTest {

  @Test
  public void loadsProfilesTokenAndDefaultsFromCommonsConfiguration() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("label.token", "  shared-secret  ");
    config.setProperty("document.printers", "receipt1, bar2,receipt1");
    config.setProperty("document.receipt1.queue", "EPSON_TM_T88V");
    config.setProperty("document.bar2.queue", "EPSON_BAR_80");
    config.setProperty("document.bar2.queue.capacity", "35");

    DocumentPrinterProfile.LoadResult result = DocumentPrinterProfile.load(config);

    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals("shared-secret", result.token());
    assertTrue(result.hasToken());
    assertEquals(2, result.profiles().size());
    assertEquals(500, result.maxLines());
    DocumentPrinterProfile receipt = result.profiles().get("receipt1");
    assertEquals("EPSON_TM_T88V", receipt.queue());
    assertEquals(DocumentPrinterProfile.DEFAULT_QUEUE_CAPACITY, receipt.queueCapacity());
    DocumentPrinterProfile bar = result.profiles().get("bar2");
    assertEquals("EPSON_BAR_80", bar.queue());
    assertEquals(35, bar.queueCapacity());
  }

  @Test
  public void loadsFromJavaPropertiesAndSupportsCustomMaxLines() {
    Properties props = new Properties();
    props.setProperty("label.token", "tok");
    props.setProperty("document.max.lines", "120");
    props.setProperty("document.printers", "receipt1");
    props.setProperty("document.receipt1.queue", "Q1");

    DocumentPrinterProfile.LoadResult result = DocumentPrinterProfile.load(props);

    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals(120, result.maxLines());
    assertEquals(new DocumentPrinterProfile("receipt1", "Q1", 20), result.profiles().get("receipt1"));
  }

  @Test
  public void skipsInvalidProfilesAndFallsBackForInvalidMaxLines() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("document.max.lines", "not-a-number");
    config.setProperty("document.printers", "good, missingQueue, badCapacity");
    config.setProperty("document.good.queue", "GOOD_Q");
    config.setProperty("document.badCapacity.queue", "BAD_Q");
    config.setProperty("document.badCapacity.queue.capacity", "0");

    DocumentPrinterProfile.LoadResult result = DocumentPrinterProfile.load(config);

    assertEquals(1, result.profiles().size());
    assertTrue(result.profiles().containsKey("good"));
    assertEquals(2, result.invalidProfiles().size());
    assertEquals("missingQueue", result.invalidProfiles().get(0).profileId());
    assertTrue(result.invalidProfiles().get(0).reason().contains("missing required property"));
    assertEquals("badCapacity", result.invalidProfiles().get(1).profileId());
    assertEquals(DocumentPrinterProfile.DEFAULT_MAX_LINES, result.maxLines());
  }

  @Test
  public void reportsProfileWithoutTokenButStillLoadsIt() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("document.printers", "receipt1");
    config.setProperty("document.receipt1.queue", "Q1");

    DocumentPrinterProfile.LoadResult result = DocumentPrinterProfile.load(config);

    assertEquals(1, result.profiles().size());
    assertFalse(result.hasToken());
    assertEquals("", result.token());
    assertTrue(result.hasPrintablePrinter());
  }

  @Test
  public void validatesProfileArguments() {
    assertIllegalArgument(() -> new DocumentPrinterProfile(" ", "Q", 20));
    assertIllegalArgument(() -> new DocumentPrinterProfile("bad\u001bid", "Q", 20));
    assertIllegalArgument(() -> new DocumentPrinterProfile("id", " ", 20));
    assertIllegalArgument(() -> new DocumentPrinterProfile("id", "Q", 0));
    assertIllegalArgument(() -> new DocumentPrinterProfile("id", "Q", -1));
    assertIllegalArgument(() -> DocumentPrinterProfile.load((PropertiesConfiguration) null));
    assertIllegalArgument(() -> DocumentPrinterProfile.load((Properties) null));
  }

  private static void assertIllegalArgument(Runnable action) {
    try {
      action.run();
      throw new AssertionError("expected IllegalArgumentException");
    } catch (IllegalArgumentException expected) {
      // expected
    }
  }

  @Test
  public void emptyLoadResultHasNoProfilesTokenOrPrintablePrinter() {
    DocumentPrinterProfile.LoadResult empty = DocumentPrinterProfile.LoadResult.empty();
    assertTrue(empty.profiles().isEmpty());
    assertTrue(empty.invalidProfiles().isEmpty());
    assertFalse(empty.hasToken());
    assertFalse(empty.hasPrintablePrinter());
    assertEquals(DocumentPrinterProfile.DEFAULT_MAX_LINES, empty.maxLines());
    assertFalse(empty.toString().contains("token='"));
  }
}
