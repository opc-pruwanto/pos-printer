package id.modefashion.printer.gui;

import id.modefashion.printer.PrintServer;
import id.modefashion.printer.label.LabelService;
import id.modefashion.printer.util.Helper;
import java.util.concurrent.TimeUnit;
import org.apache.commons.configuration.ConfigurationException;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PrintServerController {
    private static final Logger logger = LoggerFactory.getLogger(PrintServerController.class);
    static final int DEFAULT_STOP_TIMEOUT_MS = (int) PrintServer.DEFAULT_LABEL_SHUTDOWN_WAIT_MS;

    interface ConfigLoader {
        PropertiesConfiguration load(String configFile) throws ConfigurationException;
    }

    interface ReceiptPrinterChecker {
        boolean exists(String printerName);
    }

    interface LabelServiceFactory {
        LabelService create(PropertiesConfiguration config);
    }

    interface PrintServerFactory {
        PrintServer create(PropertiesConfiguration config, LabelService labelService);
    }

    private PrintServer server;
    private LabelService labelService;
    private Thread serverThread;
    private boolean running = false;
    private final String configFile;
    private final int stopTimeoutMs;
    private final ConfigLoader configLoader;
    private final ReceiptPrinterChecker receiptPrinterChecker;
    private final LabelServiceFactory labelServiceFactory;
    private final PrintServerFactory printServerFactory;

    public PrintServerController() {
        this(
            "printer.properties",
            DEFAULT_STOP_TIMEOUT_MS,
            PrinterConfigHelper::load,
            printerName -> Helper.findPrinterByName(printerName) != null,
            LabelService::fromConfig,
            PrintServer::new);
    }

    PrintServerController(
            String configFile,
            int stopTimeoutMs,
            ConfigLoader configLoader,
            ReceiptPrinterChecker receiptPrinterChecker,
            LabelServiceFactory labelServiceFactory,
            PrintServerFactory printServerFactory) {
        this.configFile = configFile;
        this.stopTimeoutMs = stopTimeoutMs;
        this.configLoader = configLoader;
        this.receiptPrinterChecker = receiptPrinterChecker;
        this.labelServiceFactory = labelServiceFactory;
        this.printServerFactory = printServerFactory;
    }

    public boolean startServer() {
        if (running) return false;
        LabelService createdLabelService = null;
        try {
            PropertiesConfiguration config = configLoader.load(configFile);
            String printerName = config.getString("printer.name");
            if (!receiptPrinterChecker.exists(printerName)) {
                System.err.println("Printer not found: " + printerName);
                return false;
            }
            createdLabelService = createLabelServiceSafely(config);
            PrintServer createdServer = printServerFactory.create(config, createdLabelService);
            server = createdServer;
            labelService = createdLabelService;
            serverThread = new Thread(() -> {
                createdServer.start();
            }, "print-server-main");
            serverThread.setDaemon(true);
            serverThread.start();
            running = true;
            return true;
        } catch (ConfigurationException | RuntimeException e) {
            if (createdLabelService != null) {
                createdLabelService.shutdown();
            }
            server = null;
            labelService = null;
            serverThread = null;
            running = false;
            e.printStackTrace();
            return false;
        }
    }

    private LabelService createLabelServiceSafely(PropertiesConfiguration config) {
        try {
            LabelService svc = labelServiceFactory.create(config);
            if (svc == null) {
                logger.error("LabelService factory returned null; label printing disabled");
                return LabelService.disabled("Label printing is disabled due to startup failure");
            }
            return svc;
        } catch (Throwable t) {
            if (t instanceof VirtualMachineError) {
                throw (VirtualMachineError) t;
            }
            logger.error(
                "Failed to initialize LabelService; label printing disabled while receipt server starts",
                t);
            return LabelService.disabled("Label printing is disabled due to startup failure");
        }
    }

    public boolean stopServer() {
        if (!running) return false;
        PrintServer serverToStop = server;
        LabelService serviceToStop = labelService;
        Thread threadToJoin = serverThread;
        boolean stoppedCleanly = true;
        try {
            if (serverToStop != null) {
                serverToStop.stop(stopTimeoutMs);
            }
            if (threadToJoin != null) {
                threadToJoin.join(2000); // Wait for thread to finish
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            stoppedCleanly = false;
            logger.warn("Interrupted while stopping print server", e);
        } catch (Exception e) {
            stoppedCleanly = false;
            logger.error("Error while stopping print server", e);
        } finally {
            if (serviceToStop != null) {
                serviceToStop.shutdown();
                try {
                    if (!serviceToStop.awaitTermination(stopTimeoutMs, TimeUnit.MILLISECONDS)) {
                        logger.warn(
                            "Timed out after {} ms waiting for label queues to terminate during stop",
                            stopTimeoutMs);
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            running = false;
            server = null;
            labelService = null;
            serverThread = null;
        }
        return stoppedCleanly;
    }

    public boolean isRunning() {
        return running;
    }

    public LabelService getLabelService() {
        return labelService;
    }
}
