package id.modefashion.printer.gui;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import id.modefashion.printer.label.LabelPrinterProfile;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class PrinterConfigHelperTest {

  @Rule public TemporaryFolder tempFolder = new TemporaryFolder();

  @Test
  public void roundTripSavePreservesLabelKeysCommaListsAndComments() throws Exception {
    File propsFile = tempFolder.newFile("printer.properties");
    String initial =
        "#Printer\n"
            + "printer.port = 20001\n"
            + "printer.name = PandaPOS\n"
            + "\n"
            + "#Font default is A, but can use B or C\n"
            + "font.family = Font_A_Default\n"
            + "# font.family = Font_B\n"
            + "\n"
            + "#Font size default is 1\n"
            + "font.size = _1\n"
            + "\n"
            + "# Label printers\n"
            + "label.printers = a,b\n"
            + "label.token = tok,with,comma\n"
            + "label.max.labels = 40\n"
            + "label.a.queue = ARGOX_A\n"
            + "label.a.col.x.dots = 16,368\n"
            + "label.b.queue = ARGOX_B\n"
            + "label.b.col.x.dots = 20, 380\n";
    Files.write(propsFile.toPath(), initial.getBytes(StandardCharsets.UTF_8));

    PropertiesConfiguration loaded = PrinterConfigHelper.load(propsFile);
    PrinterConfigHelper.saveReceiptSettings(
        loaded, propsFile, "20002", "ReceiptQueue", "Font_B", "_2");

    String savedText = new String(Files.readAllBytes(propsFile.toPath()), StandardCharsets.UTF_8);
    assertTrue("header comment preserved", savedText.contains("#Printer"));
    assertTrue("commented font option preserved", savedText.contains("# font.family = Font_B"));
    assertTrue("label comment preserved", savedText.contains("# Label printers"));
    assertTrue(
        "comma list label.printers must stay unsplit/unescaped:\n" + savedText,
        savedText.contains("label.printers = a,b"));
    assertTrue(
        "comma list label.a.col.x.dots must stay unsplit/unescaped:\n" + savedText,
        savedText.contains("label.a.col.x.dots = 16,368"));
    assertTrue(
        "comma list label.b.col.x.dots must stay unsplit/unescaped:\n" + savedText,
        savedText.contains("label.b.col.x.dots = 20, 380"));
    assertTrue(
        "token containing commas must stay intact:\n" + savedText,
        savedText.contains("label.token = tok,with,comma"));

    PropertiesConfiguration reloaded = PrinterConfigHelper.load(propsFile);
    assertEquals("20002", reloaded.getString("printer.port"));
    assertEquals(20002, reloaded.getInt("printer.port"));
    assertEquals("ReceiptQueue", reloaded.getString("printer.name"));
    assertEquals("Font_B", reloaded.getString("font.family"));
    assertEquals("_2", reloaded.getString("font.size"));

    LabelPrinterProfile.LoadResult profiles = LabelPrinterProfile.load(reloaded);
    assertTrue(profiles.invalidProfiles().isEmpty());
    assertEquals("tok,with,comma", profiles.token());
    assertEquals(40, profiles.maxLabels());
    assertEquals(2, profiles.profiles().size());
    assertArrayEquals(new int[] {16, 368}, profiles.profile("a").geometry().getColXDots());
    assertArrayEquals(new int[] {20, 380}, profiles.profile("b").geometry().getColXDots());
  }

  @Test
  public void repoPrinterPropertiesKeepsExistingReceiptKeysAndDisablesLabelsByDefault()
      throws Exception {
    File repoProps = new File("printer.properties");
    assertTrue("printer.properties should exist at repo root", repoProps.isFile());

    PropertiesConfiguration config = PrinterConfigHelper.load(repoProps);
    assertEquals(20001, config.getInt("printer.port"));
    assertEquals("PandaPOS", config.getString("printer.name"));
    assertEquals("Font_A_Default", config.getString("font.family"));
    assertEquals("_1", config.getString("font.size"));

    LabelPrinterProfile.LoadResult labelResult = LabelPrinterProfile.load(config);
    assertTrue(labelResult.profiles().isEmpty());
    assertTrue(labelResult.invalidProfiles().isEmpty());
    assertFalse(labelResult.hasToken());
  }
}
