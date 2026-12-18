package id.modefashion.printer;

import org.apache.commons.configuration.ConfigurationException;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.github.anastaciocintra.output.PrinterOutputStream;
import id.modefashion.printer.gui.PrinterConfigHelper;
import id.modefashion.printer.label.LabelService;

/**
 * MPOS Java Printer
 * 
 * @author: purwaren
 */
public class App {
  private static final Logger logger = LoggerFactory.getLogger(App.class);
  private static final int SHUTDOWN_TIMEOUT_MS = (int) PrintServer.DEFAULT_LABEL_SHUTDOWN_WAIT_MS;

  public static void main(String[] args) {
    try {
      PropertiesConfiguration config = PrinterConfigHelper.load("printer.properties");
      logger.info("Initialize application....");
      logger.info("Printer use : " + config.getString("printer.name"));

      if (config.getString("printer.name").isEmpty()) {
        logger.info("Usage: java -jar xyz.jar (\"printer name\")");
        logger.info("Printer list to use:");
        String[] printServicesNames = PrinterOutputStream.getListPrintServicesNames();
        for (String printServiceName : printServicesNames) {
          logger.info(printServiceName);
        }

        System.exit(0);
      }

      LabelService labelService = LabelService.fromConfigOrDisabled(config);
      PrintServer server;
      try {
        server = new PrintServer(config, labelService);
      } catch (Throwable t) {
        labelService.shutdown();
        throw t;
      }
      Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
        @Override
        public void run() {
          try {
            server.stop(SHUTDOWN_TIMEOUT_MS);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            labelService.shutdown();
          }
        }
      }, "print-server-shutdown"));
      server.start();
      logger.info("Websocket server is runnig on port {}", config.getInt("printer.port"));
    } catch (ConfigurationException e) {
      e.printStackTrace();
    }
  }
}
