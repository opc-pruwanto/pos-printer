package id.modefashion.printer.gui;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import id.modefashion.printer.PrintServer;
import id.modefashion.printer.label.LabelJobQueue;
import id.modefashion.printer.label.LabelPrinterProfile;
import id.modefashion.printer.label.LabelRowPrinter;
import id.modefashion.printer.label.LabelService;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.RawPrintTransport;
import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.configuration.PropertiesConfiguration;
import org.junit.Test;

public class PrintServerControllerTest {

  private static final long TIMEOUT_SECONDS = 5L;

  private static PropertiesConfiguration baseConfig() {
    PropertiesConfiguration config = new PropertiesConfiguration();
    config.setProperty("printer.port", 0);
    config.setProperty("printer.name", "ReceiptPrinter");
    return config;
  }

  @Test
  public void startServerStillStartsReceiptsWhenLabelServiceInitThrowsError() {
    PrintServer mockServer = mock(PrintServer.class);
    doNothing().when(mockServer).start();

    PrintServerController controller =
        new PrintServerController(
            "printer.properties",
            2000,
            file -> baseConfig(),
            name -> true,
            cfg -> {
              throw new LinkageError("simulated font/AWT init error");
            },
            (cfg, labelSvc) -> mockServer);

    assertTrue(controller.startServer());
    assertTrue(controller.isRunning());
    assertNotNull(controller.getLabelService());
    assertTrue(controller.getLabelService().isDisabled());
    assertTrue(controller.getLabelService().profileIds().isEmpty());
    assertFalse(CalibrationHelper.isEnabled(controller.isRunning(), controller.getLabelService()));

    assertTrue(controller.stopServer());
    assertFalse(controller.isRunning());
    assertNull(controller.getLabelService());
  }

  @Test
  public void stopServerResetsStateAndShutsDownLabelServiceWhenServerStopThrows() throws Exception {
    LabelService mockLabelService = mock(LabelService.class);
    PrintServer mockServer = mock(PrintServer.class);
    doNothing().when(mockServer).start();
    doThrow(new RuntimeException("simulated stop failure")).when(mockServer).stop(anyInt());

    PrintServerController controller =
        new PrintServerController(
            "printer.properties",
            1000,
            file -> baseConfig(),
            name -> true,
            cfg -> mockLabelService,
            (cfg, labelSvc) -> mockServer);

    assertTrue(controller.startServer());
    assertTrue(controller.isRunning());
    assertNotNull(controller.getLabelService());

    assertFalse(controller.stopServer());
    assertFalse("running must be false even when stop throws", controller.isRunning());
    assertNull("labelService must be cleared even when stop throws", controller.getLabelService());
    assertFalse(CalibrationHelper.isEnabled(controller.isRunning(), controller.getLabelService()));
    verify(mockLabelService).shutdown();
    verify(mockLabelService).awaitTermination(1000L, TimeUnit.MILLISECONDS);
  }

  @Test
  public void stopThenStartAwaitsPreviousQueueTerminationSoWritersNeverOverlap() throws Exception {
    CountDownLatch firstWriteEntered = new CountDownLatch(1);
    CountDownLatch releaseFirstWrite = new CountDownLatch(1);
    AtomicInteger activeWriters = new AtomicInteger(0);
    AtomicInteger maxConcurrentWriters = new AtomicInteger(0);
    AtomicInteger createCount = new AtomicInteger(0);

    RawPrintTransport sharedTransport =
        data -> {
          int concurrent = activeWriters.incrementAndGet();
          maxConcurrentWriters.accumulateAndGet(concurrent, Math::max);
          try {
            if (firstWriteEntered.getCount() > 0) {
              firstWriteEntered.countDown();
              // Simulate an OS spooler write that is not cancelled by interrupting the queue
              // consumer on shutdown; keep the write in-flight until the test releases it.
              boolean released = false;
              while (!released) {
                try {
                  released = releaseFirstWrite.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                  // shutdown() interrupts the consumer once; test controls release explicitly
                }
              }
            }
          } finally {
            activeWriters.decrementAndGet();
          }
        };

    LabelPrinterProfile profile = LabelPrinterProfile.defaults("argox1", "ARGOX_RAW");
    Map<String, LabelPrinterProfile> profileMap = new LinkedHashMap<String, LabelPrinterProfile>();
    profileMap.put("argox1", profile);
    LabelPrinterProfile.LoadResult loadResult =
        new LabelPrinterProfile.LoadResult(
            profileMap,
            Collections.<LabelPrinterProfile.InvalidProfile>emptyList(),
            "secret-token",
            40);

    CountDownLatch stopEntered = new CountDownLatch(1);
    PrintServerController controller =
        new PrintServerController(
            "printer.properties",
            5000,
            file -> baseConfig(),
            name -> true,
            cfg -> {
              createCount.incrementAndGet();
              return new LabelService(
                  loadResult,
                  p ->
                      new LabelJobQueue(
                          p,
                          sharedTransport,
                          new LabelRowPrinter(p),
                          RetryPolicy.noRetry(),
                          Clock.systemUTC()),
                  Clock.systemUTC());
            },
            (cfg, labelSvc) -> {
              PrintServer server = spy(new PrintServer(cfg, labelSvc));
              doNothing().when(server).start();
              try {
                doAnswer(
                        inv -> {
                          stopEntered.countDown();
                          return null;
                        })
                    .when(server)
                    .stop(anyInt());
              } catch (InterruptedException e) {
                throw new AssertionError(e);
              }
              return server;
            });

    assertTrue(controller.startServer());
    LabelService firstService = controller.getLabelService();
    CountDownLatch firstJobDone = new CountDownLatch(1);
    firstService.calibrate("argox1", reply -> firstJobDone.countDown());
    assertTrue(firstWriteEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));

    // Stop in a background thread: stopServer() must wait for firstService's in-flight write.
    CountDownLatch stopReturned = new CountDownLatch(1);
    AtomicBoolean stopResult = new AtomicBoolean(false);
    AtomicReference<Throwable> stopErr = new AtomicReference<Throwable>();
    Thread stopThread =
        new Thread(
            () -> {
              try {
                stopResult.set(controller.stopServer());
              } catch (Throwable t) {
                stopErr.set(t);
              } finally {
                stopReturned.countDown();
              }
            });
    stopThread.start();

    assertTrue(stopEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertFalse("stopServer must still be waiting while write is in-flight", stopReturned.getCount() == 0);

    // Release the in-flight write; stopServer() must complete only after the write & consumer exit.
    releaseFirstWrite.countDown();
    assertTrue(stopReturned.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertNull(stopErr.get());
    assertTrue(stopResult.get());
    assertTrue(firstJobDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertTrue(firstService.awaitTermination(0, TimeUnit.MILLISECONDS));

    // Now restart and run a job on the new service: writers never overlapped.
    assertTrue(controller.startServer());
    assertEquals(2, createCount.get());
    CountDownLatch secondJobDone = new CountDownLatch(1);
    controller.getLabelService().calibrate("argox1", reply -> secondJobDone.countDown());
    assertTrue(secondJobDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
    assertEquals(1, maxConcurrentWriters.get());
    assertTrue(controller.stopServer());
  }

  private static void assertEquals(int expected, int actual) {
    org.junit.Assert.assertEquals(expected, actual);
  }
}
