package id.modefashion.printer.label;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.junit.Test;

public class LabelPrinterProfileTest {

  @Test
  public void loadsHardwareProvenDefaultsFromCommonsConfiguration() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("label.printers", "argox1");
    config.setProperty("label.argox1.queue", "ARGOX_RAW");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(config);

    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals("", result.token());
    assertFalse(result.hasToken());
    assertEquals(40, result.maxLabels());
    assertEquals(1, result.profiles().size());

    LabelPrinterProfile p = result.profile("argox1");
    assertNotNull(p);
    assertEquals("argox1", p.id());
    assertEquals("ARGOX_RAW", p.queue());
    assertEquals("ppla", p.language());
    assertEquals(203, p.dpi());
    assertEquals(8, p.dotsPerMm());
    assertEquals(LabelGeometry.defaults(), p.geometry());
    assertEquals(1.5, p.liftMm(), 1e-9);
    assertEquals(15, p.liftTenthMm());
    assertEquals('A', p.imageModule());
    assertEquals(20, p.queueCapacity());
  }

  @Test
  public void loadsHardwareProvenDefaultsFromJavaProperties() {
    Properties props = new Properties();
    props.setProperty("label.printers", "argox1");
    props.setProperty("label.argox1.queue", "ARGOX_RAW");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(props);

    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals(LabelPrinterProfile.defaults("argox1", "ARGOX_RAW"), result.profile("argox1"));
  }

  @Test
  public void parsesEveryKeyFromSpecSection51() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("label.printers", "argox1, argox2");
    config.setProperty("label.token", "site-secret-123");
    config.setProperty("label.max.labels", "60");

    config.setProperty("label.argox1.queue", "ARGOX_BAR");
    config.setProperty("label.argox1.language", "PPLA");
    config.setProperty("label.argox1.dpi", "300");
    config.setProperty("label.argox1.row.width.dots", "800");
    config.setProperty("label.argox1.columns", "2");
    config.setProperty("label.argox1.col.x.dots", "20,420");
    config.setProperty("label.argox1.box.w.dots", "360");
    config.setProperty("label.argox1.box.h.dots", "280");
    config.setProperty("label.argox1.margin.dots", "16");
    config.setProperty("label.argox1.lift.mm", "2.5");
    config.setProperty("label.argox1.image.module", "D");
    config.setProperty("label.argox1.queue.capacity", "50");

    config.setProperty("label.argox2.queue", "ARGOX_KITCHEN");
    config.setProperty("label.argox2.columns", "1");
    config.setProperty("label.argox2.col.x.dots", "0");
    config.setProperty("label.argox2.row.width.dots", "320");
    config.setProperty("label.argox2.box.w.dots", "320");
    config.setProperty("label.argox2.margin.dots", "0");
    config.setProperty("label.argox2.lift.mm", "0");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(config);

    assertTrue("Unexpected invalid profiles: " + result.invalidProfiles(), result.invalidProfiles().isEmpty());
    assertEquals("site-secret-123", result.token());
    assertTrue(result.hasToken());
    assertEquals(60, result.maxLabels());
    assertEquals(2, result.profiles().size());

    LabelPrinterProfile p1 = result.profile("argox1");
    assertEquals("ARGOX_BAR", p1.queue());
    assertEquals("ppla", p1.language());
    assertEquals(300, p1.dpi());
    assertEquals(12, p1.dotsPerMm());
    assertEquals(800, p1.geometry().getRowWidthDots());
    assertEquals(280, p1.geometry().getRowHeightDots());
    assertEquals(2, p1.geometry().getColumnCount());
    assertArrayEquals(new int[] {20, 420}, p1.geometry().getColXDots());
    assertEquals(360, p1.geometry().getBoxWDots());
    assertEquals(280, p1.geometry().getBoxHDots());
    assertEquals(16, p1.geometry().getMarginDots());
    assertEquals(2.5, p1.liftMm(), 1e-9);
    assertEquals(25, p1.liftTenthMm());
    assertEquals('D', p1.imageModule());
    assertEquals(50, p1.queueCapacity());

    LabelPrinterProfile p2 = result.profile("argox2");
    assertEquals("ARGOX_KITCHEN", p2.queue());
    assertEquals(1, p2.geometry().getColumnCount());
    assertArrayEquals(new int[] {0}, p2.geometry().getColXDots());
    assertEquals(0, p2.geometry().getMarginDots());
    assertEquals(0, p2.liftTenthMm());
  }

  @Test
  public void parsesCommaListsWhenCommonsDelimiterParsingIsDisabled() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setDelimiterParsingDisabled(true);
    config.setProperty("label.printers", "p1, p2");
    config.setProperty("label.p1.queue", "Q1");
    config.setProperty("label.p1.col.x.dots", "16,368");
    config.setProperty("label.p2.queue", "Q2");
    config.setProperty("label.p2.col.x.dots", "20, 360");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(config);

    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals(2, result.profiles().size());
    assertArrayEquals(new int[] {16, 368}, result.profile("p1").geometry().getColXDots());
    assertArrayEquals(new int[] {20, 360}, result.profile("p2").geometry().getColXDots());
  }

  @Test
  public void emptyConfigProducesNoProfilesAndNoErrors() {
    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(new PropertiesConfiguration());

    assertTrue(result.profiles().isEmpty());
    assertTrue(result.invalidProfiles().isEmpty());
    assertEquals("", result.token());
    assertFalse(result.hasToken());
    assertEquals(40, result.maxLabels());
  }

  @Test
  public void invalidProfilesAreSkippedWithReasonWithoutThrowingOrDroppingValidOnes() {
    Properties props = new Properties();
    props.setProperty(
        "label.printers",
        "good, noQueue, badLang, badDpi, badWidthMod8, badWidthNeg, badCols, "
            + "colMismatch, boxOverflow, boxOverlap, badMargin, badLift, badModule, badCap");

    props.setProperty("label.good.queue", "ARGOX_OK");

    // noQueue: missing queue

    props.setProperty("label.badLang.queue", "Q");
    props.setProperty("label.badLang.language", "pplb");

    props.setProperty("label.badDpi.queue", "Q");
    props.setProperty("label.badDpi.dpi", "0");

    props.setProperty("label.badWidthMod8.queue", "Q");
    props.setProperty("label.badWidthMod8.row.width.dots", "685");

    props.setProperty("label.badWidthNeg.queue", "Q");
    props.setProperty("label.badWidthNeg.row.width.dots", "-8");

    props.setProperty("label.badCols.queue", "Q");
    props.setProperty("label.badCols.columns", "0");

    props.setProperty("label.colMismatch.queue", "Q");
    props.setProperty("label.colMismatch.columns", "2");
    props.setProperty("label.colMismatch.col.x.dots", "16,200,368");

    props.setProperty("label.boxOverflow.queue", "Q");
    props.setProperty("label.boxOverflow.row.width.dots", "688");
    props.setProperty("label.boxOverflow.col.x.dots", "16,400");
    props.setProperty("label.boxOverflow.box.w.dots", "304");

    props.setProperty("label.boxOverlap.queue", "Q");
    props.setProperty("label.boxOverlap.col.x.dots", "16,300");
    props.setProperty("label.boxOverlap.box.w.dots", "304");

    props.setProperty("label.badMargin.queue", "Q");
    props.setProperty("label.badMargin.margin.dots", "-1");

    props.setProperty("label.badLift.queue", "Q");
    props.setProperty("label.badLift.lift.mm", "-0.5");

    props.setProperty("label.badModule.queue", "Q");
    props.setProperty("label.badModule.image.module", "AB");

    props.setProperty("label.badCap.queue", "Q");
    props.setProperty("label.badCap.queue.capacity", "0");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(props);

    assertEquals(1, result.profiles().size());
    assertNotNull(result.profile("good"));
    assertNull(result.profile("noQueue"));

    Map<String, String> reasons = new HashMap<String, String>();
    for (LabelPrinterProfile.InvalidProfile inv : result.invalidProfiles()) {
      assertNotNull(inv.reason());
      assertFalse("Empty reason for " + inv.profileId(), inv.reason().trim().isEmpty());
      reasons.put(inv.profileId(), inv.reason());
    }

    assertEquals(13, reasons.size());
    assertTrue(reasons.containsKey("noQueue"));
    assertTrue(reasons.containsKey("badLang"));
    assertTrue(reasons.containsKey("badDpi"));
    assertTrue(reasons.containsKey("badWidthMod8"));
    assertTrue(reasons.containsKey("badWidthNeg"));
    assertTrue(reasons.containsKey("badCols"));
    assertTrue(reasons.containsKey("colMismatch"));
    assertTrue(reasons.containsKey("boxOverflow"));
    assertTrue(reasons.containsKey("boxOverlap"));
    assertTrue(reasons.containsKey("badMargin"));
    assertTrue(reasons.containsKey("badLift"));
    assertTrue(reasons.containsKey("badModule"));
    assertTrue(reasons.containsKey("badCap"));
  }

  @Test
  public void tokenIsNeverExposedInToString() {
    String secret = "TOP_SECRET_SITE_TOKEN_987654,withcomma";
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("label.printers", "argox1");
    config.setProperty("label.token", secret);
    config.setProperty("label.argox1.queue", "ARGOX_RAW");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(config);

    assertEquals(secret, result.token());
    assertTrue(result.hasToken());
    assertFalse(result.toString().contains("TOP_SECRET_SITE_TOKEN_987654"));
    assertFalse(result.toString().contains(secret));
    assertFalse(result.profile("argox1").toString().contains("TOP_SECRET_SITE_TOKEN_987654"));
  }

  @Test
  public void invalidMaxLabelsFallsBackToDefaultWithoutThrowing() {
    Properties props = new Properties();
    props.setProperty("label.max.labels", "not-a-number");
    props.setProperty("label.printers", "argox1");
    props.setProperty("label.argox1.queue", "ARGOX_RAW");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(props);

    assertEquals(40, result.maxLabels());
    assertEquals(1, result.profiles().size());
    assertTrue(result.invalidProfiles().isEmpty());
  }

  @Test(expected = IllegalArgumentException.class)
  public void loadResultRejectsZeroMaxLabels() {
    new LabelPrinterProfile.LoadResult(
        java.util.Collections.<String, LabelPrinterProfile>emptyMap(),
        java.util.Collections.<LabelPrinterProfile.InvalidProfile>emptyList(),
        "",
        0);
  }

  @Test(expected = IllegalArgumentException.class)
  public void loadResultRejectsNegativeMaxLabels() {
    new LabelPrinterProfile.LoadResult(
        java.util.Collections.<String, LabelPrinterProfile>emptyMap(),
        java.util.Collections.<LabelPrinterProfile.InvalidProfile>emptyList(),
        "tok",
        -10);
  }

  @Test
  public void skipsProfilesWithDimensionsExceedingUpperCap() {
    Properties props = new Properties();
    props.setProperty("label.printers", "good, hugeWidth, hugeHeight");
    props.setProperty("label.good.queue", "ARGOX_OK");

    props.setProperty("label.hugeWidth.queue", "Q");
    props.setProperty("label.hugeWidth.row.width.dots", "4104");

    props.setProperty("label.hugeHeight.queue", "Q");
    props.setProperty("label.hugeHeight.box.h.dots", "240000");

    LabelPrinterProfile.LoadResult result = LabelPrinterProfile.load(props);

    assertEquals(1, result.profiles().size());
    assertNotNull(result.profile("good"));
    assertNull(result.profile("hugeWidth"));
    assertNull(result.profile("hugeHeight"));
    assertEquals(2, result.invalidProfiles().size());
  }
}
