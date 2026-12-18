package id.modefashion.printer.label;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.dto.ReceiptLineData;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class LabelProtocolTest {
  private static final String TOKEN = "s3cr3t-label-token-XYZ";
  private static final Set<String> PRINTERS =
      Collections.unmodifiableSet(new HashSet<String>(Arrays.asList("argox1", "argox2")));

  private static String repeat(char c, int count) {
    StringBuilder sb = new StringBuilder(count);
    for (int i = 0; i < count; i++) {
      sb.append(c);
    }
    return sb.toString();
  }

  private static JsonObject baseLabelRequest() {
    JsonObject label = new JsonObject();
    label.addProperty("station", "BAR");
    label.addProperty("time", "14:32");
    label.addProperty("orderRef", "Meja 12");
    label.addProperty("itemName", "ES KOPI SUSU GULA AREN (LARGE)");
    label.addProperty("unit", "1/3");
    label.addProperty("guest", "Budi");
    label.addProperty("note", "less ice, no sugar, pisah gula aren ya kak");

    JsonArray labels = new JsonArray();
    labels.add(label);

    JsonObject req = new JsonObject();
    req.addProperty("v", 1);
    req.addProperty("type", "label");
    req.addProperty("jobId", "c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11");
    req.addProperty("printer", "argox1");
    req.addProperty("token", TOKEN);
    req.add("labels", labels);
    return req;
  }

  private static JsonObject baseCalibrateRequest() {
    JsonObject req = new JsonObject();
    req.addProperty("v", 1);
    req.addProperty("type", "calibrate");
    req.addProperty("jobId", "cal-job-1");
    req.addProperty("printer", "argox1");
    req.addProperty("token", TOKEN);
    return req;
  }

  // ---- isV1 routing detection ----

  @Test
  public void isV1AcceptsOnlyJsonObjectsWithNumericVersionOne() {
    assertTrue(LabelProtocol.isV1("{\"v\": 1}"));
    assertTrue(LabelProtocol.isV1(baseLabelRequest().toString()));
    assertTrue(LabelProtocol.isV1(baseCalibrateRequest().toString()));
    assertTrue(LabelProtocol.isV1("  \n {\"v\":1,\"type\":\"calibrate\"} \t "));
  }

  @Test
  public void isV1RejectsLegacyReceiptArrayPlainStringsInvalidJsonAndOtherVersions() {
    // Legacy receipt JSON array matching ReceiptWorker / ReceiptLineData.
    List<ReceiptLineData> legacyReceipt =
        Arrays.asList(
            new ReceiptLineData(ReceiptLineData.TYPE_TXT, "BIESTRO CAFE"),
            new ReceiptLineData(ReceiptLineData.TYPE_TXT, "Meja 12 - Kopi Susu"));
    String legacyJson = new Gson().toJson(legacyReceipt);
    assertFalse(LabelProtocol.isV1(legacyJson));

    // Legacy plain receipt text (ReceiptWorkerString).
    assertFalse(LabelProtocol.isV1("PLAIN RECEIPT TEXT\nTOTAL: 50000"));
    assertFalse(LabelProtocol.isV1("{\"v\": 1} trailing garbage"));

    // Arrays, strings, primitives, null, empty, invalid JSON.
    assertFalse(LabelProtocol.isV1(null));
    assertFalse(LabelProtocol.isV1(""));
    assertFalse(LabelProtocol.isV1("   "));
    assertFalse(LabelProtocol.isV1("[]"));
    assertFalse(LabelProtocol.isV1("[{\"v\": 1}]"));
    assertFalse(LabelProtocol.isV1("\"{\\\"v\\\": 1}\""));
    assertFalse(LabelProtocol.isV1("1"));
    assertFalse(LabelProtocol.isV1("true"));
    assertFalse(LabelProtocol.isV1("null"));
    assertFalse(LabelProtocol.isV1("{not valid json"));
    assertFalse(LabelProtocol.isV1("{v: 1}"));

    // Wrong v types / values.
    assertFalse(LabelProtocol.isV1("{}"));
    assertFalse(LabelProtocol.isV1("{\"v\": \"1\"}"));
    assertFalse(LabelProtocol.isV1("{\"v\": 2}"));
    assertFalse(LabelProtocol.isV1("{\"v\": 0}"));
    assertFalse(LabelProtocol.isV1("{\"v\": 1.5}"));
    assertFalse(LabelProtocol.isV1("{\"v\": true}"));
    assertFalse(LabelProtocol.isV1("{\"v\": null}"));
    assertFalse(LabelProtocol.isV1("{\"v\": [1]}"));
  }

  // ---- Happy-path parsing ----

  @Test
  public void parsesValidLabelRequest() {
    LabelProtocol.ParseResult result =
        LabelProtocol.parse(baseLabelRequest().toString(), PRINTERS, TOKEN, 40);

    assertTrue(result.isOk());
    LabelJob job = result.getJob();
    assertNotNull(job);
    assertEquals(LabelJob.Type.LABEL, job.getType());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", job.getJobId());
    assertEquals("argox1", job.getPrinterId());
    assertEquals(1, job.getLabels().size());

    LabelData label = job.getLabels().get(0);
    assertEquals("BAR", label.getStation());
    assertEquals("14:32", label.getTime());
    assertEquals("Meja 12", label.getOrderRef());
    assertEquals("ES KOPI SUSU GULA AREN (LARGE)", label.getItemName());
    assertEquals("1/3", label.getUnit());
    assertEquals("Budi", label.getGuest());
    assertEquals("less ice, no sugar, pisah gula aren ya kak", label.getNote());
  }

  @Test
  public void parsesValidCalibrateRequestWithEmptyLabels() {
    LabelProtocol.ParseResult result =
        LabelProtocol.parse(baseCalibrateRequest().toString(), PRINTERS, TOKEN, 40);

    assertTrue(result.isOk());
    LabelJob job = result.getJob();
    assertEquals(LabelJob.Type.CALIBRATE, job.getType());
    assertEquals("cal-job-1", job.getJobId());
    assertEquals("argox1", job.getPrinterId());
    assertTrue(job.getLabels().isEmpty());

    // Explicit empty array or null labels is also accepted on calibrate.
    JsonObject withEmptyArray = baseCalibrateRequest();
    withEmptyArray.add("labels", new JsonArray());
    assertTrue(LabelProtocol.parse(withEmptyArray.toString(), PRINTERS, TOKEN, 40).isOk());
  }

  @Test
  public void acceptsExactlyMaxLabels() {
    JsonObject req = baseLabelRequest();
    JsonArray labels = new JsonArray();
    for (int i = 1; i <= 40; i++) {
      JsonObject l = new JsonObject();
      l.addProperty("itemName", "Item " + i);
      l.addProperty("unit", i + "/40");
      labels.add(l);
    }
    req.add("labels", labels);

    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);
    assertTrue(result.isOk());
    assertEquals(40, result.getJob().getLabels().size());
  }

  // ---- Error codes (one or more tests per §4.3 validation error code) ----

  @Test
  public void badRequestOnInvalidJsonOrNonObjectOrWrongVersion() {
    LabelProtocol.ParseResult invalidJson =
        LabelProtocol.parse("{broken", PRINTERS, TOKEN, 40);
    assertFalse(invalidJson.isOk());
    assertNull(invalidJson.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, invalidJson.getErrorCode());

    LabelProtocol.ParseResult jsonArray =
        LabelProtocol.parse("[1, 2, 3]", PRINTERS, TOKEN, 40);
    assertFalse(jsonArray.isOk());
    assertNull(jsonArray.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, jsonArray.getErrorCode());

    JsonObject wrongVersion = baseLabelRequest();
    wrongVersion.addProperty("v", 2);
    LabelProtocol.ParseResult v2 =
        LabelProtocol.parse(wrongVersion.toString(), PRINTERS, TOKEN, 40);
    assertFalse(v2.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", v2.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, v2.getErrorCode());
  }

  @Test
  public void badRequestOnMissingBlankOrOverlongJobId() {
    JsonObject missing = baseLabelRequest();
    missing.remove("jobId");
    LabelProtocol.ParseResult r1 = LabelProtocol.parse(missing.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r1.isOk());
    assertNull(r1.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r1.getErrorCode());

    JsonObject blank = baseLabelRequest();
    blank.addProperty("jobId", "   ");
    LabelProtocol.ParseResult r2 = LabelProtocol.parse(blank.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r2.isOk());
    assertNull(r2.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r2.getErrorCode());

    // 64 chars accepted, 65 chars rejected (not truncated).
    JsonObject maxOk = baseLabelRequest();
    maxOk.addProperty("jobId", repeat('a', 64));
    assertTrue(LabelProtocol.parse(maxOk.toString(), PRINTERS, TOKEN, 40).isOk());

    JsonObject tooLong = baseLabelRequest();
    tooLong.addProperty("jobId", repeat('a', 65));
    LabelProtocol.ParseResult r3 = LabelProtocol.parse(tooLong.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r3.isOk());
    assertNull(r3.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r3.getErrorCode());

    JsonObject numericJobId = baseLabelRequest();
    numericJobId.addProperty("jobId", 12345);
    LabelProtocol.ParseResult r4 =
        LabelProtocol.parse(numericJobId.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r4.isOk());
    assertNull(r4.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r4.getErrorCode());
  }

  @Test
  public void unauthorizedWhenConfiguredTokenEmptyOrRequestTokenMissingOrWrong() {
    // Empty/blank/null configured token refuses every request.
    LabelProtocol.ParseResult emptyConfigured =
        LabelProtocol.parse(baseLabelRequest().toString(), PRINTERS, "", 40);
    assertFalse(emptyConfigured.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", emptyConfigured.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, emptyConfigured.getErrorCode());

    LabelProtocol.ParseResult nullConfigured =
        LabelProtocol.parse(baseCalibrateRequest().toString(), PRINTERS, null, 40);
    assertFalse(nullConfigured.isOk());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, nullConfigured.getErrorCode());

    LabelProtocol.ParseResult blankConfigured =
        LabelProtocol.parse(baseLabelRequest().toString(), PRINTERS, "   ", 40);
    assertFalse(blankConfigured.isOk());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, blankConfigured.getErrorCode());

    // Missing token field.
    JsonObject missingToken = baseLabelRequest();
    missingToken.remove("token");
    LabelProtocol.ParseResult rMissing =
        LabelProtocol.parse(missingToken.toString(), PRINTERS, TOKEN, 40);
    assertFalse(rMissing.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", rMissing.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, rMissing.getErrorCode());

    // Wrong token.
    JsonObject wrongToken = baseLabelRequest();
    wrongToken.addProperty("token", "wrong-secret");
    LabelProtocol.ParseResult rWrong =
        LabelProtocol.parse(wrongToken.toString(), PRINTERS, TOKEN, 40);
    assertFalse(rWrong.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", rWrong.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, rWrong.getErrorCode());

    // Token with extra surrounding spaces is not silently trimmed.
    JsonObject paddedToken = baseLabelRequest();
    paddedToken.addProperty("token", " " + TOKEN + " ");
    LabelProtocol.ParseResult rPadded =
        LabelProtocol.parse(paddedToken.toString(), PRINTERS, TOKEN, 40);
    assertFalse(rPadded.isOk());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, rPadded.getErrorCode());

    // Non-string token.
    JsonObject numericToken = baseLabelRequest();
    numericToken.addProperty("token", 1234);
    LabelProtocol.ParseResult rNum =
        LabelProtocol.parse(numericToken.toString(), PRINTERS, TOKEN, 40);
    assertFalse(rNum.isOk());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, rNum.getErrorCode());
  }

  @Test
  public void unknownPrinterErrorCode() {
    JsonObject req = baseLabelRequest();
    req.addProperty("printer", "argox99");
    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);

    assertFalse(result.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", result.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNKNOWN_PRINTER, result.getErrorCode());
  }

  @Test
  public void tooManyLabelsErrorCode() {
    JsonObject req = baseLabelRequest();
    JsonArray labels = new JsonArray();
    for (int i = 1; i <= 41; i++) {
      JsonObject l = new JsonObject();
      l.addProperty("itemName", "Item " + i);
      l.addProperty("unit", i + "/41");
      labels.add(l);
    }
    req.add("labels", labels);

    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);
    assertFalse(result.isOk());
    assertEquals("c1f0e7a2-6d8e-4a59-9a63-0b7f1c2f5e11", result.getErrorJobId());
    assertEquals(LabelProtocol.CODE_TOO_MANY_LABELS, result.getErrorCode());
  }

  @Test
  public void badRequestOnUnknownTypeEmptyLabelsNonArrayLabelsOrMissingRequiredLabelFields() {
    // Unknown type.
    JsonObject unknownType = baseLabelRequest();
    unknownType.addProperty("type", "receipt");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(unknownType.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Zero labels on label request -> BAD_REQUEST.
    JsonObject zeroLabels = baseLabelRequest();
    zeroLabels.add("labels", new JsonArray());
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(zeroLabels.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // labels not an array -> BAD_REQUEST.
    JsonObject labelsNotArray = baseLabelRequest();
    labelsNotArray.addProperty("labels", "not-an-array");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(labelsNotArray.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Label element not an object -> BAD_REQUEST.
    JsonObject nonObjectElem = baseLabelRequest();
    JsonArray badArr = new JsonArray();
    badArr.add("hello");
    nonObjectElem.add("labels", badArr);
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(nonObjectElem.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Missing itemName -> BAD_REQUEST.
    JsonObject missingItemName = baseLabelRequest();
    missingItemName.getAsJsonArray("labels").get(0).getAsJsonObject().remove("itemName");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(missingItemName.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Blank itemName -> BAD_REQUEST.
    JsonObject blankItemName = baseLabelRequest();
    blankItemName.getAsJsonArray("labels").get(0).getAsJsonObject().addProperty("itemName", "   ");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(blankItemName.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Missing unit -> BAD_REQUEST.
    JsonObject missingUnit = baseLabelRequest();
    missingUnit.getAsJsonArray("labels").get(0).getAsJsonObject().remove("unit");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(missingUnit.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Non-string optional field -> BAD_REQUEST.
    JsonObject badOptional = baseLabelRequest();
    badOptional.getAsJsonArray("labels").get(0).getAsJsonObject().addProperty("guest", 999);
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(badOptional.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // Non-empty labels on calibrate -> BAD_REQUEST.
    JsonObject calibrateWithLabels = baseCalibrateRequest();
    calibrateWithLabels.add("labels", baseLabelRequest().get("labels"));
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(calibrateWithLabels.toString(), PRINTERS, TOKEN, 40).getErrorCode());
  }

  @Test
  public void enforcesCheckOrderShapeThenJobIdThenTokenThenPrinterThenLabels() {
    // 1. Bad jobId beats wrong token and unknown printer.
    JsonObject badJobIdAndToken = baseLabelRequest();
    badJobIdAndToken.addProperty("jobId", "");
    badJobIdAndToken.addProperty("token", "wrong");
    badJobIdAndToken.addProperty("printer", "nope");
    assertEquals(
        LabelProtocol.CODE_BAD_REQUEST,
        LabelProtocol.parse(badJobIdAndToken.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // 2. Wrong token beats unknown printer and bad labels (and unknown type).
    JsonObject wrongTokenAndPrinter = baseLabelRequest();
    wrongTokenAndPrinter.addProperty("token", "wrong");
    wrongTokenAndPrinter.addProperty("printer", "nope");
    wrongTokenAndPrinter.add("labels", new JsonArray());
    assertEquals(
        LabelProtocol.CODE_UNAUTHORIZED,
        LabelProtocol.parse(wrongTokenAndPrinter.toString(), PRINTERS, TOKEN, 40).getErrorCode());

    // 3. Empty configured token beats unknown type and unknown printer.
    JsonObject emptyTokenBadType = baseLabelRequest();
    emptyTokenBadType.addProperty("type", "bogus");
    emptyTokenBadType.addProperty("printer", "nope");
    assertEquals(
        LabelProtocol.CODE_UNAUTHORIZED,
        LabelProtocol.parse(emptyTokenBadType.toString(), PRINTERS, "", 40).getErrorCode());

    // 4. Unknown printer beats too-many-labels / empty labels.
    JsonObject unknownPrinterAndManyLabels = baseLabelRequest();
    unknownPrinterAndManyLabels.addProperty("printer", "nope");
    unknownPrinterAndManyLabels.add("labels", new JsonArray());
    assertEquals(
        LabelProtocol.CODE_UNKNOWN_PRINTER,
        LabelProtocol.parse(unknownPrinterAndManyLabels.toString(), PRINTERS, TOKEN, 40)
            .getErrorCode());
  }

  // ---- Trimming & length caps ----

  @Test
  public void trimsAllStringsAndConvertsEmptyOptionalFieldsToNull() {
    JsonObject label = new JsonObject();
    label.addProperty("station", "   BAR  ");
    label.addProperty("time", "   ");
    label.addProperty("orderRef", "");
    label.addProperty("itemName", "  Kopi Susu  ");
    label.addProperty("unit", "  1/2  ");
    label.add("guest", null);
    // note omitted completely

    JsonArray labels = new JsonArray();
    labels.add(label);

    JsonObject req = new JsonObject();
    req.addProperty("v", 1);
    req.addProperty("type", " label ");
    req.addProperty("jobId", "  job-trim-1  ");
    req.addProperty("printer", "  argox1  ");
    req.addProperty("token", TOKEN);
    req.add("labels", labels);

    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);
    assertTrue(result.isOk());

    LabelJob job = result.getJob();
    assertEquals("job-trim-1", job.getJobId());
    assertEquals("argox1", job.getPrinterId());

    LabelData parsed = job.getLabels().get(0);
    assertEquals("BAR", parsed.getStation());
    assertNull(parsed.getTime());
    assertNull(parsed.getOrderRef());
    assertEquals("Kopi Susu", parsed.getItemName());
    assertEquals("1/2", parsed.getUnit());
    assertNull(parsed.getGuest());
    assertNull(parsed.getNote());
  }

  @Test
  public void truncatesEveryFieldToItsConfiguredCapWithoutRejecting() {
    String longStation = "  " + repeat('S', 40) + "  ";
    String longTime = "  " + repeat('T', 40) + "  ";
    String longOrderRef = "  " + repeat('O', 40) + "  ";
    String longItemName = "  " + repeat('I', 120) + "  ";
    String longUnit = "  " + repeat('U', 40) + "  ";
    String longGuest = "  " + repeat('G', 40) + "  ";
    String longNote = "  " + repeat('N', 250) + "  ";

    JsonObject label = new JsonObject();
    label.addProperty("station", longStation);
    label.addProperty("time", longTime);
    label.addProperty("orderRef", longOrderRef);
    label.addProperty("itemName", longItemName);
    label.addProperty("unit", longUnit);
    label.addProperty("guest", longGuest);
    label.addProperty("note", longNote);

    JsonArray labels = new JsonArray();
    labels.add(label);

    JsonObject req = baseLabelRequest();
    req.add("labels", labels);

    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);
    assertTrue(result.isOk());

    LabelData parsed = result.getJob().getLabels().get(0);
    assertEquals(repeat('S', 24), parsed.getStation());
    assertEquals(repeat('T', 24), parsed.getTime());
    assertEquals(repeat('O', 24), parsed.getOrderRef());
    assertEquals(repeat('I', 80), parsed.getItemName());
    assertEquals(repeat('U', 24), parsed.getUnit());
    assertEquals(repeat('G', 24), parsed.getGuest());
    assertEquals(repeat('N', 160), parsed.getNote());
  }

  // ---- Token confidentiality ----

  @Test
  public void tokenNeverAppearsInLabelJobToStringOrErrorMessages() {
    LabelProtocol.ParseResult ok =
        LabelProtocol.parse(baseLabelRequest().toString(), PRINTERS, TOKEN, 40);
    assertTrue(ok.isOk());
    assertFalse(ok.getJob().toString().contains(TOKEN));
    assertFalse(ok.toString().contains(TOKEN));

    String wrongSecret = "wrong-secret-should-not-leak-999";
    JsonObject badAuth = baseLabelRequest();
    badAuth.addProperty("token", wrongSecret);
    LabelProtocol.ParseResult unauth =
        LabelProtocol.parse(badAuth.toString(), PRINTERS, TOKEN, 40);
    assertFalse(unauth.isOk());
    assertFalse(unauth.getErrorMessage().contains(TOKEN));
    assertFalse(unauth.getErrorMessage().contains(wrongSecret));
    assertFalse(unauth.toErrorReplyJson().contains(TOKEN));
    assertFalse(unauth.toErrorReplyJson().contains(wrongSecret));
    assertFalse(unauth.toString().contains(TOKEN));
    assertFalse(unauth.toString().contains(wrongSecret));

    // Also when configured token is empty.
    LabelProtocol.ParseResult emptyCfg =
        LabelProtocol.parse(badAuth.toString(), PRINTERS, "", 40);
    assertFalse(emptyCfg.isOk());
    assertFalse(emptyCfg.toErrorReplyJson().contains(wrongSecret));
  }

  // ---- Reply JSON builders ----

  @Test
  public void okReplyMatchesSpecSchema() {
    String json = LabelProtocol.okReply("job-123", 2, 3, 2140L);
    JsonObject obj = JsonParser.parseString(json).getAsJsonObject();

    assertEquals(6, obj.size());
    assertEquals(1, obj.get("v").getAsInt());
    assertEquals("job-123", obj.get("jobId").getAsString());
    assertEquals("ok", obj.get("status").getAsString());
    assertEquals(2, obj.get("rows").getAsInt());
    assertEquals(3, obj.get("labels").getAsInt());
    assertEquals(2140L, obj.get("ms").getAsLong());
  }

  @Test
  public void errorReplyMatchesSpecSchemaWithNonNullAndNullJobId() {
    String withJobId =
        LabelProtocol.errorReply(
            "job-456", LabelProtocol.CODE_PRINTER_UNAVAILABLE, "queue ARGOX_RAW not found");
    JsonObject obj1 = JsonParser.parseString(withJobId).getAsJsonObject();
    assertEquals(5, obj1.size());
    assertEquals(1, obj1.get("v").getAsInt());
    assertEquals("job-456", obj1.get("jobId").getAsString());
    assertEquals("error", obj1.get("status").getAsString());
    assertEquals("PRINTER_UNAVAILABLE", obj1.get("code").getAsString());
    assertEquals("queue ARGOX_RAW not found", obj1.get("message").getAsString());

    String withNullJobId =
        LabelProtocol.errorReply(null, LabelProtocol.CODE_BAD_REQUEST, "invalid JSON");
    JsonObject obj2 = JsonParser.parseString(withNullJobId).getAsJsonObject();
    assertEquals(5, obj2.size());
    assertEquals(1, obj2.get("v").getAsInt());
    assertTrue(obj2.has("jobId"));
    JsonElement jobIdEl = obj2.get("jobId");
    assertTrue(jobIdEl.isJsonNull());
    assertEquals("error", obj2.get("status").getAsString());
    assertEquals("BAD_REQUEST", obj2.get("code").getAsString());
    assertEquals("invalid JSON", obj2.get("message").getAsString());
  }

  // ---- F-03: oversize v1 payload cap & single-pass inspectV1 ----

  @Test
  public void oversizeV1MessageIsDetectedAndRejectedWithBadRequestBeforeDomParse() {
    StringBuilder sb = new StringBuilder(LabelProtocol.MAX_V1_MESSAGE_LENGTH + 2048);
    sb.append("{\"v\":1,\"type\":\"label\",\"jobId\":\"big-1\",\"printer\":\"argox1\",");
    sb.append("\"token\":\"").append(TOKEN).append("\",\"labels\":[{\"itemName\":\"");
    while (sb.length() <= LabelProtocol.MAX_V1_MESSAGE_LENGTH + 128) {
      sb.append('X');
    }
    sb.append("\",\"unit\":\"1/1\"}]}");
    String oversizeV1 = sb.toString();
    assertTrue(oversizeV1.length() > LabelProtocol.MAX_V1_MESSAGE_LENGTH);

    LabelProtocol.V1Envelope env = LabelProtocol.inspectV1(oversizeV1);
    assertTrue(env.isV1());
    assertTrue(env.isOversize());
    assertTrue(LabelProtocol.isV1(oversizeV1));

    LabelProtocol.ParseResult fromEnv = LabelProtocol.parse(env, PRINTERS, TOKEN, 40);
    assertFalse(fromEnv.isOk());
    assertNull(fromEnv.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, fromEnv.getErrorCode());

    LabelProtocol.ParseResult fromStr = LabelProtocol.parse(oversizeV1, PRINTERS, TOKEN, 40);
    assertFalse(fromStr.isOk());
    assertNull(fromStr.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, fromStr.getErrorCode());
  }

  @Test
  public void oversizeLegacyReceiptArrayIsNotTreatedAsV1() {
    StringBuilder sb = new StringBuilder(LabelProtocol.MAX_V1_MESSAGE_LENGTH + 2048);
    sb.append("[{\"type\":\"img/png\",\"content\":\"");
    while (sb.length() <= LabelProtocol.MAX_V1_MESSAGE_LENGTH + 128) {
      sb.append('A');
    }
    sb.append("\"}]");
    String oversizeLegacy = sb.toString();

    LabelProtocol.V1Envelope env = LabelProtocol.inspectV1(oversizeLegacy);
    assertFalse(env.isV1());
    assertFalse(env.isOversize());
    assertFalse(LabelProtocol.isV1(oversizeLegacy));
  }

  @Test
  public void singlePassInspectAndParseMatchesDirectParse() {
    String json = baseLabelRequest().toString();
    LabelProtocol.V1Envelope env = LabelProtocol.inspectV1(json);
    assertTrue(env.isV1());
    assertFalse(env.isOversize());

    LabelProtocol.ParseResult viaEnv = LabelProtocol.parse(env, PRINTERS, TOKEN, 40);
    LabelProtocol.ParseResult direct = LabelProtocol.parse(json, PRINTERS, TOKEN, 40);
    assertTrue(viaEnv.isOk());
    assertEquals(direct.getJob(), viaEnv.getJob());
  }

  // ---- F-07: empty token precedence, printer length cap, control char rejection & log sanitize ----

  @Test
  public void emptyConfiguredTokenReturnsUnauthorizedBeforeJobIdOrOtherValidation() {
    LabelProtocol.ParseResult noJobId =
        LabelProtocol.parse("{\"v\":1,\"type\":\"calibrate\"}", PRINTERS, "", 40);
    assertFalse(noJobId.isOk());
    assertNull(noJobId.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, noJobId.getErrorCode());

    LabelProtocol.ParseResult blankJobId =
        LabelProtocol.parse("{\"v\":1,\"jobId\":\"\",\"type\":\"bogus\"}", PRINTERS, "   ", 40);
    assertFalse(blankJobId.isOk());
    assertNull(blankJobId.getErrorJobId());
    assertEquals(LabelProtocol.CODE_UNAUTHORIZED, blankJobId.getErrorCode());
  }

  @Test
  public void rejectsJobIdAndPrinterContainingControlCharsAndCapsPrinterLength() {
    JsonObject crlfJobId = baseLabelRequest();
    crlfJobId.addProperty("jobId", "job-1\r\nFORGED LOG LINE");
    LabelProtocol.ParseResult r1 = LabelProtocol.parse(crlfJobId.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r1.isOk());
    assertNull(r1.getErrorJobId());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r1.getErrorCode());

    JsonObject tabJobId = baseLabelRequest();
    tabJobId.addProperty("jobId", "job\t1");
    LabelProtocol.ParseResult r2 = LabelProtocol.parse(tabJobId.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r2.isOk());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r2.getErrorCode());

    JsonObject overlongPrinter = baseLabelRequest();
    overlongPrinter.addProperty("printer", repeat('p', LabelProtocol.MAX_PRINTER_ID_LENGTH + 1));
    LabelProtocol.ParseResult r3 =
        LabelProtocol.parse(overlongPrinter.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r3.isOk());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r3.getErrorCode());
    assertFalse(r3.getErrorMessage().contains(repeat('p', 65)));

    JsonObject crlfPrinter = baseLabelRequest();
    crlfPrinter.addProperty("printer", "argox1\nforged");
    LabelProtocol.ParseResult r4 =
        LabelProtocol.parse(crlfPrinter.toString(), PRINTERS, TOKEN, 40);
    assertFalse(r4.isOk());
    assertEquals(LabelProtocol.CODE_BAD_REQUEST, r4.getErrorCode());

    assertEquals("a\\rb\\nc\\td?e", LabelProtocol.sanitizeForLog("a\rb\nc\td\u0000e"));
  }

  // ---- F-10: surrogate-pair safe capping ----

  @Test
  public void capDoesNotSplitSurrogatePairAtFieldLengthBoundary() {
    String emoji = "\uD83D\uDE00"; // 2 UTF-16 chars
    JsonObject label = new JsonObject();
    label.addProperty("station", repeat('S', 23) + emoji + "tail");
    label.addProperty("itemName", repeat('I', 79) + emoji + "tail");
    label.addProperty("unit", "1/1");
    label.addProperty("note", repeat('N', 159) + emoji + "tail");

    JsonArray labels = new JsonArray();
    labels.add(label);
    JsonObject req = baseLabelRequest();
    req.add("labels", labels);

    LabelProtocol.ParseResult result = LabelProtocol.parse(req.toString(), PRINTERS, TOKEN, 40);
    assertTrue(result.isOk());
    LabelData parsed = result.getJob().getLabels().get(0);

    // Boundary fell between high and low surrogate -> dropped the trailing high surrogate cleanly.
    assertEquals(repeat('S', 23), parsed.getStation());
    assertEquals(repeat('I', 79), parsed.getItemName());
    assertEquals(repeat('N', 159), parsed.getNote());
    assertFalse(Character.isHighSurrogate(parsed.getNote().charAt(parsed.getNote().length() - 1)));
  }
}
