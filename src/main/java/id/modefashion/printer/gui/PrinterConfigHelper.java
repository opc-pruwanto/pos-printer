package id.modefashion.printer.gui;

import java.io.File;
import org.apache.commons.configuration.ConfigurationException;
import org.apache.commons.configuration.PropertiesConfiguration;

/**
 * Loads and saves {@code printer.properties} with list-delimiter parsing disabled so comma-separated
 * label settings (e.g. {@code label.printers = a,b} and {@code label.argox1.col.x.dots = 16,368})
 * and tokens containing commas are preserved intact across config dialog saves.
 */
public final class PrinterConfigHelper {

  private PrinterConfigHelper() {}

  /** Loads a properties file by path/name with delimiter parsing disabled. */
  public static PropertiesConfiguration load(String fileName) throws ConfigurationException {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setDelimiterParsingDisabled(true);
    config.setFileName(fileName);
    config.load();
    return config;
  }

  /** Loads a properties {@link File} with delimiter parsing disabled. */
  public static PropertiesConfiguration load(File file) throws ConfigurationException {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setDelimiterParsingDisabled(true);
    config.load(file);
    return config;
  }

  /**
   * Updates the four receipt properties edited in the GUI dialog and saves {@code config} to
   * {@code targetFile}, leaving comments and all {@code label.*} properties untouched.
   */
  public static void saveReceiptSettings(
      PropertiesConfiguration config,
      File targetFile,
      String port,
      String printerName,
      String fontFamily,
      String fontSize)
      throws ConfigurationException {
    config.setDelimiterParsingDisabled(true);
    config.setProperty("printer.port", port);
    config.setProperty("printer.name", printerName);
    config.setProperty("font.family", fontFamily);
    config.setProperty("font.size", fontSize);
    config.save(targetFile);
  }
}
