package id.modefashion.printer.document;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.label.LabelProtocol;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public class DocumentProtocolTest {
  private static final String TOKEN = "s3cr3t-document-token-XYZ";
  private static final Set<String> PRINTERS =
      Collections.unmodifiableSet(new HashSet<String>(Arrays.asList("receipt-printer", "bar-80")));

  private static JsonObject baseRequest() {
    JsonObject req = new JsonObject();
    req.addProperty("v", 1);
    req.addProperty("type", "document");
    req.addProperty("jobId", "doc-1");
    req.addProperty("printer", "receipt-printer");
    req.addProperty("token", TOKEN);

    JsonArray lines = new JsonArray();
    JsonObject mark = new JsonObject();
    mark.addProperty("text", "      *** COPY / REPRINT ***");
    mark.addProperty("style", "large");
    lines.add(mark);
    JsonObject body = new JsonObject();
    body.addProperty("text", "Total                            25.000");
    lines.add(body);
    JsonObject bold = new JsonObject();
    bold.addProperty("text", "Meja 12");
    bold.addProperty("style", "bold");
    lines.add(bold);

    JsonObject document = new JsonObject();
    document.addProperty("kind", "receipt");
    document.addProperty("width", 42);
    document.add("lines", lines);
    document.addProperty("copies", 1);
    req.add("document", document);
    return req;
  }

  private static JsonObject documentOf(JsonObject req) {
    return req.getAsJsonObject("document");
  }

  private static JsonObject lineOf(JsonObject req, int index) {
    return documentOf(req).getAsJsonArray("lines").get(index).getAsJsonObject();
  }

  private static DocumentProtocol.ParseResult parse(JsonObject req) {
    return DocumentProtocol.parse(req.toString(), PRINTERS, TOKEN, 500);
  }

  private static void assertBadRequest(DocumentProtocol.ParseResult result) {
    assertFalse(result.isOk());
    assertEquals(DocumentProtocol.CODE_BAD_REQUEST, result.getErrorCode());
  }

  @Test
  public void parsesHappyPathPreservingLineWhitespaceAndStyles() {
    DocumentProtocol.ParseResult result = parse(baseRequest());
    assertTrue(result.isOk());
    DocumentJob job = result.getJob();
    assertEquals("doc-1", job.jobId());
    assertEquals("receipt-printer", job.printerId());
    assertEquals(DocumentKind.RECEIPT, job.document().kind());
    assertEquals(42, job.document().width());
    assertEquals(1, job.document().copies());
    assertEquals(3, job.document().lines().size());
    assertEquals("      *** COPY / REPRINT ***", job.document().lines().get(0).text());
    assertEquals(DocumentLineStyle.LARGE, job.document().lines().get(0).style());
    assertEquals(DocumentLineStyle.NORMAL, job.document().lines().get(1).style());
    assertEquals(DocumentLineStyle.BOLD, job.document().lines().get(2).style());
  }

  @Test
  public void acceptsAllDocumentKindsWidthsAndCopies() {
    for (DocumentKind kind : DocumentKind.values()) {
      JsonObject req = baseRequest();
      documentOf(req).addProperty("kind", kind.wireName());
      documentOf(req).addProperty("width", 32);
      documentOf(req).addProperty("copies", 3);
      req.addProperty("printer", "bar-80");
      DocumentProtocol.ParseResult result = parse(req);
      assertTrue(result.isOk());
      assertEquals(kind, result.getJob().document().kind());
      assertEquals(32, result.getJob().document().width());
      assertEquals(3, result.getJob().document().copies());
    }
  }

  @Test
  public void defaultsCopiesToOneAndWidthStyleWhenOmitted() {
    JsonObject req = baseRequest();
    documentOf(req).remove("copies");
    lineOf(req, 0).remove("style");
    DocumentProtocol.ParseResult result = parse(req);
    assertTrue(result.isOk());
    assertEquals(1, result.getJob().document().copies());
    assertEquals(DocumentLineStyle.NORMAL, result.getJob().document().lines().get(0).style());
  }

  @Test
  public void acceptsEmptyLineTextAndNormalizesKindStyleCase() {
    JsonObject req = baseRequest();
    documentOf(req).addProperty("kind", "TICKET");
    lineOf(req, 0).addProperty("style", "BOLD");
    lineOf(req, 0).addProperty("text", "");
    DocumentProtocol.ParseResult result = parse(req);
    assertTrue(result.isOk());
    assertEquals(DocumentKind.TICKET, result.getJob().document().kind());
    assertEquals("", result.getJob().document().lines().get(0).text());
    assertEquals(DocumentLineStyle.BOLD, result.getJob().document().lines().get(0).style());
  }

  @Test
  public void documentEnvelopeDetectionRoutesOnlyDocumentType() {
    LabelProtocol.V1Envelope doc = LabelProtocol.inspectV1(baseRequest().toString());
    assertTrue(DocumentProtocol.isDocumentEnvelope(doc));
    assertTrue(doc.isV1());

    JsonObject label = baseRequest();
    label.addProperty("type", "label");
    assertFalse(DocumentProtocol.isDocumentEnvelope(LabelProtocol.inspectV1(label.toString())));

    JsonObject calibrate = baseRequest();
    calibrate.addProperty("type", "calibrate");
    assertFalse(
        DocumentProtocol.isDocumentEnvelope(LabelProtocol.inspectV1(calibrate.toString())));
    assertFalse(DocumentProtocol.isDocumentEnvelope(LabelProtocol.inspectV1("[{\"type\":\"x\"}]")));
    assertFalse(DocumentProtocol.isDocumentEnvelope(null));
  }

  @Test
  public void rejectsMalformedAndNonVersionOneJson() {
    assertBadRequest(DocumentProtocol.parse("not json", PRINTERS, TOKEN, 500));
    assertBadRequest(DocumentProtocol.parse("[1,2]", PRINTERS, TOKEN, 500));
    JsonObject v2 = baseRequest();
    v2.addProperty("v", 2);
    assertBadRequest(DocumentProtocol.parse(v2.toString(), PRINTERS, TOKEN, 500));
  }

  @Test
  public void rejectsOversizeRequest() {
    JsonObject req = baseRequest();
    StringBuilder huge = new StringBuilder();
    for (int i = 0; i <= LabelProtocol.MAX_V1_MESSAGE_LENGTH; i++) {
      huge.append('A');
    }
    req.addProperty("pad", huge.toString());
    DocumentProtocol.ParseResult result =
        DocumentProtocol.parse(req.toString(), PRINTERS, TOKEN, 500);
    assertBadRequest(result);
    assertNull(result.getErrorJobId());
  }

  @Test
  public void rejectsBlankConfiguredTokenAsUnauthorizedWithReadableJobId() {
    DocumentProtocol.ParseResult result =
        DocumentProtocol.parse(baseRequest().toString(), PRINTERS, "  ", 500);
    assertFalse(result.isOk());
    assertEquals(DocumentProtocol.CODE_UNAUTHORIZED, result.getErrorCode());
    assertEquals("doc-1", result.getErrorJobId());
  }

  @Test
  public void rejectsMissingAndWrongToken() {
    JsonObject missing = baseRequest();
    missing.remove("token");
    assertEquals(DocumentProtocol.CODE_UNAUTHORIZED, parse(missing).getErrorCode());

    JsonObject wrong = baseRequest();
    wrong.addProperty("token", "wrong");
    assertEquals(DocumentProtocol.CODE_UNAUTHORIZED, parse(wrong).getErrorCode());
  }

  @Test
  public void rejectsMissingOrInvalidJobIdWithNullErrorJobId() {
    JsonObject missing = baseRequest();
    missing.remove("jobId");
    DocumentProtocol.ParseResult result = parse(missing);
    assertBadRequest(result);
    assertNull(result.getErrorJobId());

    JsonObject control = baseRequest();
    control.addProperty("jobId", "bad\u001bid");
    assertBadRequest(parse(control));

    JsonObject tooLong = baseRequest();
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i <= LabelProtocol.MAX_JOB_ID_LENGTH; i++) {
      sb.append('j');
    }
    tooLong.addProperty("jobId", sb.toString());
    assertBadRequest(parse(tooLong));
  }

  @Test
  public void rejectsWrongType() {
    JsonObject req = baseRequest();
    req.addProperty("type", "label");
    assertBadRequest(parse(req));
  }

  @Test
  public void rejectsMissingInvalidAndUnknownPrinter() {
    JsonObject missing = baseRequest();
    missing.remove("printer");
    assertBadRequest(parse(missing));

    JsonObject blank = baseRequest();
    blank.addProperty("printer", "  ");
    assertBadRequest(parse(blank));

    JsonObject unknown = baseRequest();
    unknown.addProperty("printer", "no-such-printer");
    DocumentProtocol.ParseResult result = parse(unknown);
    assertFalse(result.isOk());
    assertEquals(DocumentProtocol.CODE_UNKNOWN_PRINTER, result.getErrorCode());
  }

  @Test
  public void rejectsMissingDocumentAndBadShape() {
    JsonObject missing = baseRequest();
    missing.remove("document");
    assertBadRequest(parse(missing));

    JsonObject wrongShape = baseRequest();
    wrongShape.addProperty("document", "receipt");
    assertBadRequest(parse(wrongShape));
  }

  @Test
  public void rejectsUnsupportedKind() {
    JsonObject req = baseRequest();
    documentOf(req).addProperty("kind", "invoice");
    assertBadRequest(parse(req));

    JsonObject nonString = baseRequest();
    documentOf(nonString).addProperty("kind", 1);
    assertBadRequest(parse(nonString));
  }

  @Test
  public void rejectsInvalidWidth() {
    String[] badWidths = new String[] {"19", "81", "42.5", "\"42\""};
    for (String bad : badWidths) {
      JsonObject req = baseRequest();
      JsonObject doc = documentOf(req);
      doc.add("width", JsonParser.parseString(bad));
      assertBadRequest(parse(req));
    }
    JsonObject missing = baseRequest();
    documentOf(missing).remove("width");
    assertBadRequest(parse(missing));
  }

  @Test
  public void rejectsBadLinesArrayAndEnforcesMaxLineCount() {
    JsonObject missing = baseRequest();
    documentOf(missing).remove("lines");
    assertBadRequest(parse(missing));

    JsonObject notArray = baseRequest();
    documentOf(notArray).addProperty("lines", "text");
    assertBadRequest(parse(notArray));

    JsonObject empty = baseRequest();
    documentOf(empty).add("lines", new JsonArray());
    assertBadRequest(parse(empty));

    JsonObject nonObjectLine = baseRequest();
    documentOf(nonObjectLine).getAsJsonArray("lines").add("plain");
    assertBadRequest(parse(nonObjectLine));

    DocumentProtocol.ParseResult tooMany =
        DocumentProtocol.parse(baseRequest().toString(), PRINTERS, TOKEN, 2);
    assertBadRequest(tooMany);
  }

  @Test
  public void rejectsLineTextThatIsNotStringTooLongOrContainsControlChars() {
    JsonObject missing = baseRequest();
    lineOf(missing, 1).remove("text");
    assertBadRequest(parse(missing));

    JsonObject numeric = baseRequest();
    lineOf(numeric, 1).addProperty("text", 123);
    assertBadRequest(parse(numeric));

    JsonObject tooLong = baseRequest();
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i <= DocumentData.MAX_LINE_TEXT_LENGTH; i++) {
      sb.append('x');
    }
    lineOf(tooLong, 1).addProperty("text", sb.toString());
    assertBadRequest(parse(tooLong));

    // ESC/POS injection bytes and embedded newlines/tabs are rejected rather than stripped.
    String[] injections = new String[] {"\u001b@", "line1\nline2", "line1\rline2", "tab\there", "\u0000"};
    for (String bad : injections) {
      JsonObject req = baseRequest();
      lineOf(req, 1).addProperty("text", bad);
      assertBadRequest(parse(req));
    }
  }

  @Test
  public void rejectsInvalidStyleAndCopies() {
    JsonObject style = baseRequest();
    lineOf(style, 1).addProperty("style", "huge");
    assertBadRequest(parse(style));

    JsonObject styleNumber = baseRequest();
    lineOf(styleNumber, 1).addProperty("style", 1);
    assertBadRequest(parse(styleNumber));

    String[] badCopies = new String[] {"0", "6", "1.5", "\"1\""};
    for (String bad : badCopies) {
      JsonObject req = baseRequest();
      documentOf(req).add("copies", JsonParser.parseString(bad));
      assertBadRequest(parse(req));
    }
  }

  @Test
  public void serializesOkAndErrorRepliesWithProtocolV1Schema() {
    JsonObject ok = JsonParser.parseString(DocumentProtocol.okReply("doc-1", 12, 345L)).getAsJsonObject();
    assertEquals(1, ok.get("v").getAsInt());
    assertEquals("doc-1", ok.get("jobId").getAsString());
    assertEquals("ok", ok.get("status").getAsString());
    assertEquals(12, ok.get("rows").getAsInt());
    assertEquals(0, ok.get("labels").getAsInt());
    assertEquals(345L, ok.get("ms").getAsLong());

    JsonObject err =
        JsonParser.parseString(
                DocumentProtocol.errorReply("doc-2", DocumentProtocol.CODE_PRINT_FAILED, "jam"))
            .getAsJsonObject();
    assertEquals(1, err.get("v").getAsInt());
    assertEquals("doc-2", err.get("jobId").getAsString());
    assertEquals("error", err.get("status").getAsString());
    assertEquals(DocumentProtocol.CODE_PRINT_FAILED, err.get("code").getAsString());
    assertEquals("jam", err.get("message").getAsString());
  }

  @Test
  public void errorReplyUsesNullJobIdWhenUnreadable() {
    JsonObject err =
        JsonParser.parseString(
                DocumentProtocol.parse("not json", PRINTERS, TOKEN, 500).toErrorReplyJson())
            .getAsJsonObject();
    assertTrue(err.get("jobId").isJsonNull());
    assertEquals(DocumentProtocol.CODE_BAD_REQUEST, err.get("code").getAsString());
  }

  @Test
  public void toStringNeverExposesLineTextOrToken() {
    JsonObject req = baseRequest();
    lineOf(req, 1).addProperty("text", "CUSTOMER SECRET NAME 08123456789");
    DocumentProtocol.ParseResult result = parse(req);
    assertTrue(result.isOk());
    assertFalse(result.toString().contains("CUSTOMER SECRET"));
    assertFalse(result.getJob().toString().contains("CUSTOMER SECRET"));
    assertFalse(result.getJob().document().toString().contains("CUSTOMER SECRET"));
    assertFalse(result.toString().contains(TOKEN));
  }

  @Test
  public void acceptsSharedMonitorContractFixture() throws Exception {
    InputStream in = getClass().getResourceAsStream("/document-job-v1.json");
    assertTrue("fixture resource missing", in != null);
    StringBuilder json = new StringBuilder();
    BufferedReader reader =
        new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
    try {
      String line;
      while ((line = reader.readLine()) != null) {
        json.append(line).append('\n');
      }
    } finally {
      reader.close();
    }
    DocumentProtocol.ParseResult result =
        DocumentProtocol.parse(json.toString(), PRINTERS, TOKEN, 500);
    assertTrue(result.toString(), result.isOk());
    DocumentJob job = result.getJob();
    assertEquals("contract-doc-1", job.jobId());
    assertEquals("receipt-printer", job.printerId());
    assertEquals(DocumentKind.RECEIPT, job.document().kind());
    assertEquals(42, job.document().width());
    assertEquals(1, job.document().copies());
    assertTrue(job.document().lines().size() > 0);
    assertTrue(job.document().lines().get(0).text().contains("*** COPY / REPRINT ***"));
    assertEquals(DocumentLineStyle.LARGE, job.document().lines().get(0).style());
  }
}
