package id.modefashion.printer.label;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Pure parser, validator, and reply serializer for label-printing protocol v1 (spec §4).
 *
 * <p>Performs no I/O and never includes authentication tokens in parsed jobs or error messages.
 */
public final class LabelProtocol {
  public static final int PROTOCOL_VERSION = 1;

  /**
   * Maximum allowed v1 JSON message size in characters (64 KiB for ASCII, &gt;3&times; a worst-case
   * 40-label payload). Checked before building a JSON DOM so oversized frames fail fast with
   * {@link #CODE_BAD_REQUEST}.
   */
  public static final int MAX_V1_MESSAGE_LENGTH = 64 * 1024;

  public static final int MAX_JOB_ID_LENGTH = 64;
  public static final int MAX_PRINTER_ID_LENGTH = 64;
  public static final int MAX_ITEM_NAME_LENGTH = 80;
  public static final int MAX_NOTE_LENGTH = 160;
  public static final int MAX_OTHER_FIELD_LENGTH = 24;

  private static final int MAX_LOG_VALUE_LENGTH = 128;

  // Protocol v1 reply error codes (spec §4.3).
  public static final String CODE_BAD_REQUEST = "BAD_REQUEST";
  public static final String CODE_UNAUTHORIZED = "UNAUTHORIZED";
  public static final String CODE_UNKNOWN_PRINTER = "UNKNOWN_PRINTER";
  public static final String CODE_TOO_MANY_LABELS = "TOO_MANY_LABELS";
  public static final String CODE_PRINTER_UNAVAILABLE = "PRINTER_UNAVAILABLE";
  public static final String CODE_PRINT_FAILED = "PRINT_FAILED";
  public static final String CODE_QUEUE_FULL = "QUEUE_FULL";
  public static final String CODE_INTERNAL = "INTERNAL";

  private static final Gson GSON =
      new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
  private static final TypeAdapter<JsonElement> JSON_ELEMENT_ADAPTER =
      GSON.getAdapter(JsonElement.class);

  private LabelProtocol() {}

  /**
   * Single-pass routing inspection for incoming WebSocket text messages.
   *
   * <p>Non-object payloads (including all legacy receipt JSON arrays and plain text receipts) are
   * rejected in O(1) without parsing JSON. Valid v1 JSON objects within
   * {@link #MAX_V1_MESSAGE_LENGTH} are parsed once and carried in the returned {@link V1Envelope}
   * so {@link #parse(V1Envelope, Set, String, int)} does not parse JSON a second time. Oversized
   * JSON objects carrying numeric {@code "v": 1} are detected via streaming {@link JsonReader}
   * without building a DOM tree and returned as {@link V1Envelope#isOversize()}.
   *
   * <p>Never throws.
   */
  public static V1Envelope inspectV1(String text) {
    if (text == null) {
      return V1Envelope.NOT_V1;
    }
    int firstNonWs = firstNonWhitespaceIndex(text);
    if (firstNonWs < 0 || text.charAt(firstNonWs) != '{') {
      return V1Envelope.NOT_V1;
    }
    if (text.length() > MAX_V1_MESSAGE_LENGTH) {
      return isOversizeV1Object(text) ? V1Envelope.OVERSIZE_V1 : V1Envelope.NOT_V1;
    }
    try {
      JsonElement root = parseStrictJson(text);
      if (root == null || !root.isJsonObject()) {
        return V1Envelope.NOT_V1;
      }
      JsonObject obj = root.getAsJsonObject();
      return hasVersionOne(obj) ? V1Envelope.parsed(obj) : V1Envelope.NOT_V1;
    } catch (RuntimeException e) {
      return V1Envelope.NOT_V1;
    }
  }

  /**
   * Returns {@code true} only if {@code text} is a JSON object containing numeric {@code "v": 1}
   * (including oversized v1 JSON objects that will then be rejected with {@link #CODE_BAD_REQUEST}).
   * All other inputs (JSON arrays, primitives, invalid JSON, {@code "v": "1"}, {@code "v": 2},
   * {@code null}, etc.) return {@code false} and route to the legacy receipt path.
   *
   * <p>Never throws.
   */
  public static boolean isV1(String text) {
    return inspectV1(text).isV1();
  }

  /**
   * Validates an already-inspected {@link V1Envelope} without parsing JSON a second time.
   *
   * @param envelope        result of {@link #inspectV1(String)}
   * @param knownPrinters   configured valid printer profile ids (may be {@code null} or empty)
   * @param configuredToken server-configured {@code label.token}; if {@code null} or blank, every
   *                        v1 JSON object fails with {@link #CODE_UNAUTHORIZED} before any other
   *                        field validation
   * @param maxLabels       maximum allowed labels per {@code label} job (must be &ge; 1)
   * @return either a validated {@link LabelJob} or an error describing the rejection
   */
  public static ParseResult parse(
      V1Envelope envelope, Set<String> knownPrinters, String configuredToken, int maxLabels) {
    if (maxLabels < 1) {
      throw new IllegalArgumentException("maxLabels must be >= 1, got " + maxLabels);
    }
    if (envelope == null || !envelope.isV1()) {
      return ParseResult.error(null, CODE_BAD_REQUEST, "request must be a valid JSON object");
    }
    if (envelope.isOversize()) {
      return ParseResult.error(
          null,
          CODE_BAD_REQUEST,
          "request exceeds maximum allowed size of " + MAX_V1_MESSAGE_LENGTH + " characters");
    }
    return parseValidatedV1Object(envelope.root, knownPrinters, configuredToken, maxLabels);
  }

  /**
   * Parses and validates a protocol v1 request in the order: size cap &rarr; JSON shape &amp;
   * {@code v: 1} &rarr; empty configured token ({@code UNAUTHORIZED}) &rarr; {@code jobId} &rarr;
   * request {@code token} &rarr; {@code type} &rarr; {@code printer} &rarr; {@code labels}.
   *
   * @param text            raw WebSocket text frame
   * @param knownPrinters   configured valid printer profile ids (may be {@code null} or empty)
   * @param configuredToken server-configured {@code label.token}; if {@code null} or blank, every
   *                        valid v1 JSON object fails with {@link #CODE_UNAUTHORIZED}
   * @param maxLabels       maximum allowed labels per {@code label} job (must be &ge; 1)
   * @return either a validated {@link LabelJob} or an error describing the rejection
   */
  public static ParseResult parse(
      String text, Set<String> knownPrinters, String configuredToken, int maxLabels) {
    if (maxLabels < 1) {
      throw new IllegalArgumentException("maxLabels must be >= 1, got " + maxLabels);
    }

    // 0. V1 payload size cap checked before JSON parsing.
    if (text != null && text.length() > MAX_V1_MESSAGE_LENGTH) {
      return ParseResult.error(
          null,
          CODE_BAD_REQUEST,
          "request exceeds maximum allowed size of " + MAX_V1_MESSAGE_LENGTH + " characters");
    }

    // 1. JSON shape + version.
    JsonElement parsed = parseStrictJson(text);
    if (parsed == null || !parsed.isJsonObject()) {
      return ParseResult.error(null, CODE_BAD_REQUEST, "request must be a valid JSON object");
    }
    JsonObject root = parsed.getAsJsonObject();
    if (!hasVersionOne(root)) {
      String readableJobId = tryReadValidJobId(root);
      return ParseResult.error(
          readableJobId, CODE_BAD_REQUEST, "unsupported or missing protocol version 'v'");
    }

    return parseValidatedV1Object(root, knownPrinters, configuredToken, maxLabels);
  }

  private static ParseResult parseValidatedV1Object(
      JsonObject root, Set<String> knownPrinters, String configuredToken, int maxLabels) {
    String readableJobId = tryReadValidJobId(root);

    // 2. Empty configured token refuses every v1 JSON object with UNAUTHORIZED (spec §4.1).
    if (configuredToken == null || configuredToken.trim().isEmpty()) {
      return ParseResult.error(
          readableJobId, CODE_UNAUTHORIZED, "label printing is disabled: token is not configured");
    }

    // 3. jobId (required printable string without control chars, trimmed, 1..64 chars).
    if (readableJobId == null) {
      return ParseResult.error(
          null,
          CODE_BAD_REQUEST,
          "jobId must be a printable string of 1 to " + MAX_JOB_ID_LENGTH + " chars");
    }
    String jobId = readableJobId;

    // 4. token (required; constant-time compare).
    JsonElement tokenEl = root.get("token");
    if (!isJsonString(tokenEl)) {
      return ParseResult.error(jobId, CODE_UNAUTHORIZED, "missing or invalid token");
    }
    byte[] providedTokenBytes = tokenEl.getAsString().getBytes(StandardCharsets.UTF_8);
    byte[] expectedTokenBytes = configuredToken.getBytes(StandardCharsets.UTF_8);
    if (!MessageDigest.isEqual(providedTokenBytes, expectedTokenBytes)) {
      return ParseResult.error(jobId, CODE_UNAUTHORIZED, "invalid token");
    }

    // 5. type ("label" | "calibrate").
    JsonElement typeEl = root.get("type");
    if (!isJsonString(typeEl)) {
      return ParseResult.error(jobId, CODE_BAD_REQUEST, "type must be 'label' or 'calibrate'");
    }
    String typeStr = typeEl.getAsString().trim();
    LabelJob.Type jobType;
    if ("label".equals(typeStr)) {
      jobType = LabelJob.Type.LABEL;
    } else if ("calibrate".equals(typeStr)) {
      jobType = LabelJob.Type.CALIBRATE;
    } else {
      return ParseResult.error(jobId, CODE_BAD_REQUEST, "unknown request type");
    }

    // 6. printer (required printable string, 1..64 chars, must exist in knownPrinters).
    JsonElement printerEl = root.get("printer");
    if (!isJsonString(printerEl)) {
      return ParseResult.error(jobId, CODE_BAD_REQUEST, "printer must be a non-empty string");
    }
    String printerId = printerEl.getAsString().trim();
    if (printerId.isEmpty()
        || printerId.length() > MAX_PRINTER_ID_LENGTH
        || containsControlChar(printerId)) {
      return ParseResult.error(
          jobId,
          CODE_BAD_REQUEST,
          "printer must be a printable string of 1 to " + MAX_PRINTER_ID_LENGTH + " chars");
    }
    if (knownPrinters == null || !knownPrinters.contains(printerId)) {
      return ParseResult.error(jobId, CODE_UNKNOWN_PRINTER, "unknown printer '" + printerId + "'");
    }

    // 7. labels.
    if (jobType == LabelJob.Type.CALIBRATE) {
      JsonElement labelsEl = root.get("labels");
      if (labelsEl != null && !labelsEl.isJsonNull()) {
        if (!labelsEl.isJsonArray() || labelsEl.getAsJsonArray().size() > 0) {
          return ParseResult.error(
              jobId, CODE_BAD_REQUEST, "calibrate request must not include labels");
        }
      }
      return ParseResult.ok(LabelJob.calibrate(jobId, printerId));
    }

    JsonElement labelsEl = root.get("labels");
    if (labelsEl == null || !labelsEl.isJsonArray()) {
      return ParseResult.error(jobId, CODE_BAD_REQUEST, "labels must be a JSON array");
    }
    JsonArray labelsArray = labelsEl.getAsJsonArray();
    if (labelsArray.size() == 0) {
      return ParseResult.error(
          jobId, CODE_BAD_REQUEST, "labels must contain at least one label");
    }
    if (labelsArray.size() > maxLabels) {
      return ParseResult.error(
          jobId,
          CODE_TOO_MANY_LABELS,
          "too many labels: " + labelsArray.size() + " exceeds maximum " + maxLabels);
    }

    List<LabelData> labels = new ArrayList<LabelData>(labelsArray.size());
    for (int i = 0; i < labelsArray.size(); i++) {
      JsonElement elem = labelsArray.get(i);
      if (elem == null || !elem.isJsonObject()) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "] must be a JSON object");
      }
      JsonObject obj = elem.getAsJsonObject();

      String itemName = readRequiredString(obj, "itemName", MAX_ITEM_NAME_LENGTH);
      if (itemName == null) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].itemName must be a non-empty string");
      }
      String unit = readRequiredString(obj, "unit", MAX_OTHER_FIELD_LENGTH);
      if (unit == null) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].unit must be a non-empty string");
      }

      OptionalFieldResult station = readOptionalString(obj, "station", MAX_OTHER_FIELD_LENGTH);
      if (!station.valid) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].station must be a string");
      }
      OptionalFieldResult time = readOptionalString(obj, "time", MAX_OTHER_FIELD_LENGTH);
      if (!time.valid) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].time must be a string");
      }
      OptionalFieldResult orderRef = readOptionalString(obj, "orderRef", MAX_OTHER_FIELD_LENGTH);
      if (!orderRef.valid) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].orderRef must be a string");
      }
      OptionalFieldResult guest = readOptionalString(obj, "guest", MAX_OTHER_FIELD_LENGTH);
      if (!guest.valid) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].guest must be a string");
      }
      OptionalFieldResult note = readOptionalString(obj, "note", MAX_NOTE_LENGTH);
      if (!note.valid) {
        return ParseResult.error(
            jobId, CODE_BAD_REQUEST, "labels[" + i + "].note must be a string");
      }

      labels.add(
          new LabelData(
              station.value,
              time.value,
              orderRef.value,
              itemName,
              unit,
              guest.value,
              note.value));
    }

    return ParseResult.ok(LabelJob.label(jobId, printerId, labels));
  }

  /**
   * Builds a protocol v1 {@code ok} reply JSON string (spec §4.3):
   * {@code {"v":1,"jobId":"...","status":"ok","rows":...,"labels":...,"ms":...}}.
   */
  public static String okReply(String jobId, int rows, int labels, long ms) {
    if (jobId == null || jobId.isEmpty()) {
      throw new IllegalArgumentException("jobId must not be null or empty");
    }
    if (rows < 0) {
      throw new IllegalArgumentException("rows must be >= 0, got " + rows);
    }
    if (labels < 0) {
      throw new IllegalArgumentException("labels must be >= 0, got " + labels);
    }
    if (ms < 0) {
      throw new IllegalArgumentException("ms must be >= 0, got " + ms);
    }
    JsonObject obj = new JsonObject();
    obj.addProperty("v", PROTOCOL_VERSION);
    obj.addProperty("jobId", jobId);
    obj.addProperty("status", "ok");
    obj.addProperty("rows", rows);
    obj.addProperty("labels", labels);
    obj.addProperty("ms", ms);
    return GSON.toJson(obj);
  }

  /**
   * Builds a protocol v1 {@code error} reply JSON string (spec §4.3):
   * {@code {"v":1,"jobId":...,"status":"error","code":"...","message":"..."}}.
   *
   * @param jobId   request jobId if readable, or {@code null}
   * @param code    non-empty protocol error code
   * @param message human-readable error message (null treated as empty string)
   */
  public static String errorReply(String jobId, String code, String message) {
    if (code == null || code.isEmpty()) {
      throw new IllegalArgumentException("code must not be null or empty");
    }
    JsonObject obj = new JsonObject();
    obj.addProperty("v", PROTOCOL_VERSION);
    if (jobId == null) {
      obj.add("jobId", JsonNull.INSTANCE);
    } else {
      obj.addProperty("jobId", jobId);
    }
    obj.addProperty("status", "error");
    obj.addProperty("code", code);
    obj.addProperty("message", message == null ? "" : message);
    return GSON.toJson(obj);
  }

  /**
   * Escapes ISO control characters (including {@code \r}, {@code \n}, {@code \t}) and caps length
   * so untrusted request fields cannot forge log lines or flood logs.
   */
  public static String sanitizeForLog(String value) {
    if (value == null) {
      return "null";
    }
    String capped = cap(value, MAX_LOG_VALUE_LENGTH);
    StringBuilder sb = new StringBuilder(capped.length());
    for (int i = 0; i < capped.length(); i++) {
      char c = capped.charAt(i);
      if (c == '\r') {
        sb.append("\\r");
      } else if (c == '\n') {
        sb.append("\\n");
      } else if (c == '\t') {
        sb.append("\\t");
      } else if (Character.isISOControl(c)) {
        sb.append('?');
      } else {
        sb.append(c);
      }
    }
    return sb.toString();
  }

  private static int firstNonWhitespaceIndex(String text) {
    for (int i = 0; i < text.length(); i++) {
      if (!Character.isWhitespace(text.charAt(i))) {
        return i;
      }
    }
    return -1;
  }

  private static boolean isOversizeV1Object(String text) {
    try {
      JsonReader reader = new JsonReader(new StringReader(text));
      reader.setLenient(false);
      if (reader.peek() != JsonToken.BEGIN_OBJECT) {
        return false;
      }
      reader.beginObject();
      while (reader.hasNext()) {
        String name = reader.nextName();
        if ("v".equals(name)) {
          if (reader.peek() == JsonToken.NUMBER) {
            String raw = reader.nextString();
            try {
              return new BigDecimal(raw).compareTo(BigDecimal.ONE) == 0;
            } catch (NumberFormatException e) {
              return false;
            }
          }
          return false;
        }
        reader.skipValue();
      }
      return false;
    } catch (Exception e) {
      return false;
    }
  }

  private static JsonElement parseStrictJson(String text) {
    if (text == null || text.trim().isEmpty()) {
      return null;
    }
    try {
      JsonReader reader = new JsonReader(new StringReader(text));
      reader.setLenient(false);
      JsonElement element = JSON_ELEMENT_ADAPTER.read(reader);
      if (reader.peek() != JsonToken.END_DOCUMENT) {
        return null;
      }
      return element;
    } catch (Exception e) {
      return null;
    }
  }

  private static boolean hasVersionOne(JsonObject obj) {
    JsonElement v = obj.get("v");
    if (v == null || !v.isJsonPrimitive()) {
      return false;
    }
    JsonPrimitive prim = v.getAsJsonPrimitive();
    if (!prim.isNumber()) {
      return false;
    }
    try {
      BigDecimal bd = prim.getAsBigDecimal();
      return bd.compareTo(BigDecimal.ONE) == 0;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  private static String tryReadValidJobId(JsonObject root) {
    JsonElement jobIdEl = root.get("jobId");
    if (!isJsonString(jobIdEl)) {
      return null;
    }
    String trimmed = jobIdEl.getAsString().trim();
    if (trimmed.isEmpty() || trimmed.length() > MAX_JOB_ID_LENGTH || containsControlChar(trimmed)) {
      return null;
    }
    return trimmed;
  }

  static boolean containsControlChar(String value) {
    for (int i = 0; i < value.length(); i++) {
      if (Character.isISOControl(value.charAt(i))) {
        return true;
      }
    }
    return false;
  }

  private static boolean isJsonString(JsonElement el) {
    return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
  }

  private static String readRequiredString(JsonObject obj, String field, int maxLength) {
    JsonElement el = obj.get(field);
    if (!isJsonString(el)) {
      return null;
    }
    String trimmed = el.getAsString().trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    return cap(trimmed, maxLength);
  }

  private static OptionalFieldResult readOptionalString(
      JsonObject obj, String field, int maxLength) {
    JsonElement el = obj.get(field);
    if (el == null || el.isJsonNull()) {
      return OptionalFieldResult.valid(null);
    }
    if (!isJsonString(el)) {
      return OptionalFieldResult.invalid();
    }
    String trimmed = el.getAsString().trim();
    if (trimmed.isEmpty()) {
      return OptionalFieldResult.valid(null);
    }
    return OptionalFieldResult.valid(cap(trimmed, maxLength));
  }

  /**
   * Caps {@code value} to at most {@code maxLength} UTF-16 code units without splitting a
   * surrogate pair at the boundary.
   */
  static String cap(String value, int maxLength) {
    if (value.length() <= maxLength) {
      return value;
    }
    int end = maxLength;
    if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) {
      end--;
    }
    return value.substring(0, end);
  }

  /** Result of {@link LabelProtocol#inspectV1(String)} carrying a single-parsed v1 JSON object. */
  public static final class V1Envelope {
    private static final V1Envelope NOT_V1 = new V1Envelope(false, false, null);
    private static final V1Envelope OVERSIZE_V1 = new V1Envelope(true, true, null);

    private final boolean v1;
    private final boolean oversize;
    final JsonObject root;

    private V1Envelope(boolean v1, boolean oversize, JsonObject root) {
      this.v1 = v1;
      this.oversize = oversize;
      this.root = root;
    }

    static V1Envelope parsed(JsonObject root) {
      return new V1Envelope(true, false, root);
    }

    public boolean isV1() {
      return v1;
    }

    public boolean isOversize() {
      return oversize;
    }

    /**
     * Returns the parsed JSON root for routing and document validation, or {@code null} for
     * non-v1/oversize envelopes.
     */
    public JsonObject root() {
      return root;
    }

    /**
     * Returns the trimmed {@code type} string for routing ({@code label}, {@code calibrate}, or
     * {@code document}), or {@code null} when absent, non-string, or not a parsed v1 object.
     */
    public String requestType() {
      if (root == null) {
        return null;
      }
      JsonElement typeEl = root.get("type");
      if (typeEl == null
          || !typeEl.isJsonPrimitive()
          || !typeEl.getAsJsonPrimitive().isString()) {
        return null;
      }
      return typeEl.getAsString().trim();
    }
  }

  private static final class OptionalFieldResult {
    final boolean valid;
    final String value;

    private OptionalFieldResult(boolean valid, String value) {
      this.valid = valid;
      this.value = value;
    }

    static OptionalFieldResult valid(String value) {
      return new OptionalFieldResult(true, value);
    }

    static OptionalFieldResult invalid() {
      return new OptionalFieldResult(false, null);
    }
  }

  /** Outcome of {@link LabelProtocol#parse}: either a valid {@link LabelJob} or a protocol error. */
  public static final class ParseResult {
    private final LabelJob job;
    private final String errorJobId;
    private final String errorCode;
    private final String errorMessage;

    private ParseResult(
        LabelJob job, String errorJobId, String errorCode, String errorMessage) {
      this.job = job;
      this.errorJobId = errorJobId;
      this.errorCode = errorCode;
      this.errorMessage = errorMessage;
    }

    static ParseResult ok(LabelJob job) {
      return new ParseResult(job, null, null, null);
    }

    static ParseResult error(String jobId, String code, String message) {
      return new ParseResult(null, jobId, code, message);
    }

    public boolean isOk() {
      return job != null;
    }

    /** Returns the parsed {@link LabelJob}, or {@code null} when {@link #isOk()} is {@code false}. */
    public LabelJob getJob() {
      return job;
    }

    /**
     * Returns the {@code jobId} extracted from the request for error correlation, or {@code null}
     * if it was unreadable or invalid.
     */
    public String getErrorJobId() {
      return errorJobId;
    }

    public String getErrorCode() {
      return errorCode;
    }

    public String getErrorMessage() {
      return errorMessage;
    }

    /** Serializes this error as a protocol v1 error reply JSON string. */
    public String toErrorReplyJson() {
      if (isOk()) {
        throw new IllegalStateException("cannot serialize error reply for successful ParseResult");
      }
      return LabelProtocol.errorReply(errorJobId, errorCode, errorMessage);
    }

    @Override
    public String toString() {
      if (isOk()) {
        return "ParseResult{ok, job=" + job + '}';
      }
      return "ParseResult{error, jobId='"
          + errorJobId
          + "', code='"
          + errorCode
          + "', message='"
          + errorMessage
          + "'}";
    }
  }
}
