package id.modefashion.printer.gui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import id.modefashion.printer.label.LabelGeometry;
import id.modefashion.printer.label.LabelJobQueue;
import id.modefashion.printer.label.LabelPrinterProfile;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.LabelRowPrinter;
import id.modefashion.printer.label.LabelService;
import id.modefashion.printer.label.RetryPolicy;
import id.modefashion.printer.transport.PrintTransportException;
import id.modefashion.printer.transport.RawPrintTransport;
import java.time.Clock;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.After;
import org.junit.Test;

public class CalibrationHelperTest {

  private LabelService service;

  @After
  public void tearDown() throws Exception {
    if (service != null) {
      service.shutdown();
      assertTrue(service.awaitTermination(5L, TimeUnit.SECONDS));
    }
  }

  private static LabelPrinterProfile profile(String id) {
    return new LabelPrinterProfile(
        id,
        "FAKE_QUEUE_" + id,
        LabelPrinterProfile.DEFAULT_LANGUAGE,
        LabelPrinterProfile.DEFAULT_DPI,
        LabelGeometry.defaults(),
        LabelPrinterProfile.DEFAULT_LIFT_MM,
        LabelPrinterProfile.DEFAULT_IMAGE_MODULE,
        10);
  }

  private static LabelService newService(
      final RawPrintTransport transport, LabelPrinterProfile... profiles) {
    Map<String, LabelPrinterProfile> map = new LinkedHashMap<String, LabelPrinterProfile>();
    for (LabelPrinterProfile p : profiles) {
      map.put(p.id(), p);
    }
    LabelPrinterProfile.LoadResult loadResult =
        new LabelPrinterProfile.LoadResult(
            map, Collections.<LabelPrinterProfile.InvalidProfile>emptyList(), "", 40);
    return new LabelService(
        loadResult,
        new Function<LabelPrinterProfile, LabelJobQueue>() {
          @Override
          public LabelJobQueue apply(LabelPrinterProfile p) {
            return new LabelJobQueue(
                p,
                transport,
                new LabelRowPrinter(p),
                RetryPolicy.defaults(ms -> {}),
                Clock.systemUTC());
          }
        },
        Clock.systemUTC());
  }

  @Test
  public void enabledOnlyWhenServerRunningAndAtLeastOneValidProfileExists() {
    RawPrintTransport noop = bytes -> {};
    LabelService emptyService = newService(noop);
    LabelService singleService = newService(noop, profile("argox1"));
    service = singleService;

    assertFalse(CalibrationHelper.isEnabled(false, null));
    assertFalse(CalibrationHelper.isEnabled(true, null));
    assertFalse(CalibrationHelper.isEnabled(false, singleService));
    assertFalse(CalibrationHelper.isEnabled(true, emptyService));

    assertTrue(CalibrationHelper.isEnabled(true, singleService));

    singleService.shutdown();
    assertFalse(CalibrationHelper.isEnabled(true, singleService));
    emptyService.shutdown();
  }

  @Test
  public void decideProfileHandlesNoneSingleAndMultipleProfiles() {
    RawPrintTransport noop = bytes -> {};
    LabelService emptyService = newService(noop);
    LabelService singleService = newService(noop, profile("argox1"));
    LabelService multiService = newService(noop, profile("argox1"), profile("argox2"));
    service = multiService;

    CalibrationHelper.ProfileDecision stopped = CalibrationHelper.decideProfile(false, multiService);
    assertEquals(CalibrationHelper.ProfileDecision.Action.NONE, stopped.action());
    assertNull(stopped.singleProfileId());
    assertTrue(stopped.choices().isEmpty());

    CalibrationHelper.ProfileDecision none = CalibrationHelper.decideProfile(true, emptyService);
    assertEquals(CalibrationHelper.ProfileDecision.Action.NONE, none.action());
    assertNull(none.singleProfileId());
    assertTrue(none.choices().isEmpty());

    CalibrationHelper.ProfileDecision single = CalibrationHelper.decideProfile(true, singleService);
    assertEquals(CalibrationHelper.ProfileDecision.Action.SINGLE, single.action());
    assertEquals("argox1", single.singleProfileId());
    assertEquals(Collections.singletonList("argox1"), single.choices());

    CalibrationHelper.ProfileDecision choose = CalibrationHelper.decideProfile(true, multiService);
    assertEquals(CalibrationHelper.ProfileDecision.Action.CHOOSE, choose.action());
    assertNull(choose.singleProfileId());
    assertEquals(Arrays.asList("argox1", "argox2"), choose.choices());

    emptyService.shutdown();
    singleService.shutdown();
  }

  @Test
  public void formatReplyHandlesOkReply() {
    String reply = LabelProtocol.okReply("gui-cal-1", 1, 0, 37L);
    CalibrationHelper.ReplyMessage msg = CalibrationHelper.formatReply("argox1", reply);

    assertTrue(msg.isOk());
    assertNull(msg.code());
    assertEquals("Calibration Complete", msg.title());
    assertTrue(msg.message().contains("argox1"));
    assertTrue(msg.message().contains("1 row"));
    assertTrue(msg.message().contains("37 ms"));
  }

  @Test
  public void formatReplyHandlesEveryProtocolErrorCode() {
    List<String> codes =
        Arrays.asList(
            LabelProtocol.CODE_BAD_REQUEST,
            LabelProtocol.CODE_UNAUTHORIZED,
            LabelProtocol.CODE_UNKNOWN_PRINTER,
            LabelProtocol.CODE_TOO_MANY_LABELS,
            LabelProtocol.CODE_PRINTER_UNAVAILABLE,
            LabelProtocol.CODE_PRINT_FAILED,
            LabelProtocol.CODE_QUEUE_FULL,
            LabelProtocol.CODE_INTERNAL);

    for (String code : codes) {
      String detail = "detail for " + code;
      String reply = LabelProtocol.errorReply("gui-cal-err", code, detail);
      CalibrationHelper.ReplyMessage msg = CalibrationHelper.formatReply("argox1", reply);

      assertFalse(msg.isOk());
      assertEquals(code, msg.code());
      assertEquals("Calibration Failed", msg.title());
      assertTrue(msg.message().contains("argox1"));
      assertTrue(msg.message().contains(code));
      assertTrue(msg.message().contains(detail));

      // Empty message still produces a meaningful fallback text with the error code.
      String emptyMsgReply = LabelProtocol.errorReply("gui-cal-err", code, "");
      CalibrationHelper.ReplyMessage fallbackMsg =
          CalibrationHelper.formatReply("argox1", emptyMsgReply);
      assertFalse(fallbackMsg.isOk());
      assertEquals(code, fallbackMsg.code());
      assertTrue(fallbackMsg.message().contains(code));
      assertFalse(fallbackMsg.message().endsWith(": "));
    }
  }

  @Test
  public void formatReplyHandlesNullOrMalformedJson() {
    CalibrationHelper.ReplyMessage nullReply = CalibrationHelper.formatReply("argox1", null);
    assertFalse(nullReply.isOk());
    assertEquals(LabelProtocol.CODE_INTERNAL, nullReply.code());
    assertTrue(nullReply.message().contains(LabelProtocol.CODE_INTERNAL));

    CalibrationHelper.ReplyMessage badJson = CalibrationHelper.formatReply("argox1", "{not-json");
    assertFalse(badJson.isOk());
    assertEquals(LabelProtocol.CODE_INTERNAL, badJson.code());
    assertTrue(badJson.message().contains(LabelProtocol.CODE_INTERNAL));
  }

  @Test
  public void calibrateThroughLabelServiceProducesFormattedOkAndErrorReplies() throws Exception {
    final AtomicInteger writes = new AtomicInteger(0);
    RawPrintTransport flakyTransport =
        bytes -> {
          if (writes.incrementAndGet() == 1) {
            return;
          }
          throw new PrintTransportException("simulated USB write failure");
        };

    service = newService(flakyTransport, profile("argox1"));
    assertTrue(CalibrationHelper.isEnabled(true, service));

    final List<CalibrationHelper.ReplyMessage> messages =
        new CopyOnWriteArrayList<CalibrationHelper.ReplyMessage>();
    final CountDownLatch firstDone = new CountDownLatch(1);
    service.calibrate(
        "argox1",
        reply -> {
          messages.add(CalibrationHelper.formatReply("argox1", reply));
          firstDone.countDown();
        });
    assertTrue(firstDone.await(5L, TimeUnit.SECONDS));
    assertEquals(1, messages.size());
    assertTrue(messages.get(0).isOk());

    final CountDownLatch secondDone = new CountDownLatch(1);
    service.calibrate(
        "argox1",
        reply -> {
          messages.add(CalibrationHelper.formatReply("argox1", reply));
          secondDone.countDown();
        });
    assertTrue(secondDone.await(5L, TimeUnit.SECONDS));
    assertEquals(2, messages.size());
    assertFalse(messages.get(1).isOk());
    assertEquals(LabelProtocol.CODE_PRINT_FAILED, messages.get(1).code());
    assertTrue(messages.get(1).message().contains("simulated USB write failure"));
  }
}
