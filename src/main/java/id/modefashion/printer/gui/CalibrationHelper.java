package id.modefashion.printer.gui;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.modefashion.printer.label.LabelProtocol;
import id.modefashion.printer.label.LabelService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Pure, Swing-free decision and formatting logic for the GUI "Print calibration" action (P8).
 */
public final class CalibrationHelper {

  private CalibrationHelper() {}

  /** Returns {@code true} only when the server is running and at least one profile is valid. */
  public static boolean isEnabled(boolean serverRunning, LabelService labelService) {
    return !availableProfiles(serverRunning, labelService).isEmpty();
  }

  /** Returns valid profile IDs in declaration order, or an empty list if unavailable. */
  public static List<String> availableProfiles(boolean serverRunning, LabelService labelService) {
    if (!serverRunning || labelService == null || labelService.isShutdown()) {
      return Collections.emptyList();
    }
    Set<String> ids = labelService.profileIds();
    if (ids == null || ids.isEmpty()) {
      return Collections.emptyList();
    }
    return Collections.unmodifiableList(new ArrayList<String>(ids));
  }

  /** Resolves whether calibration can run immediately or needs the user to pick a profile. */
  public static ProfileDecision decideProfile(boolean serverRunning, LabelService labelService) {
    List<String> profiles = availableProfiles(serverRunning, labelService);
    if (profiles.isEmpty()) {
      return new ProfileDecision(ProfileDecision.Action.NONE, null, profiles);
    }
    if (profiles.size() == 1) {
      return new ProfileDecision(ProfileDecision.Action.SINGLE, profiles.get(0), profiles);
    }
    return new ProfileDecision(ProfileDecision.Action.CHOOSE, null, profiles);
  }

  /** Formats a protocol v1 {@link LabelService#calibrate} JSON reply into user-facing text. */
  public static ReplyMessage formatReply(String profileId, String replyJson) {
    String safeProfile =
        (profileId == null || profileId.trim().isEmpty()) ? "(unknown)" : profileId.trim();
    if (replyJson == null || replyJson.trim().isEmpty()) {
      return ReplyMessage.error(
          LabelProtocol.CODE_INTERNAL,
          "Calibration failed for '"
              + safeProfile
              + "' ["
              + LabelProtocol.CODE_INTERNAL
              + "]: empty reply from label service");
    }

    JsonObject root;
    try {
      JsonElement parsed = JsonParser.parseString(replyJson);
      if (parsed == null || !parsed.isJsonObject()) {
        return ReplyMessage.error(
            LabelProtocol.CODE_INTERNAL,
            "Calibration failed for '"
                + safeProfile
                + "' ["
                + LabelProtocol.CODE_INTERNAL
                + "]: malformed reply from label service");
      }
      root = parsed.getAsJsonObject();
    } catch (RuntimeException e) {
      return ReplyMessage.error(
          LabelProtocol.CODE_INTERNAL,
          "Calibration failed for '"
              + safeProfile
              + "' ["
              + LabelProtocol.CODE_INTERNAL
              + "]: malformed reply from label service");
    }

    String status = readString(root, "status");
    if ("ok".equals(status)) {
      int rows = readInt(root, "rows", 1);
      long ms = readLong(root, "ms", 0L);
      String rowWord = (rows == 1) ? "row" : "rows";
      return ReplyMessage.ok(
          "Calibration sent to '"
              + safeProfile
              + "' ("
              + rows
              + " "
              + rowWord
              + ", "
              + ms
              + " ms).");
    }

    if ("error".equals(status)) {
      String code = readString(root, "code");
      if (code == null || code.isEmpty()) {
        code = LabelProtocol.CODE_INTERNAL;
      }
      String detail = readString(root, "message");
      if (detail == null || detail.isEmpty()) {
        detail = defaultMessageForCode(code);
      }
      return ReplyMessage.error(
          code, "Calibration failed for '" + safeProfile + "' [" + code + "]: " + detail);
    }

    return ReplyMessage.error(
        LabelProtocol.CODE_INTERNAL,
        "Calibration failed for '"
            + safeProfile
            + "' ["
            + LabelProtocol.CODE_INTERNAL
            + "]: unexpected reply status");
  }

  private static String defaultMessageForCode(String code) {
    if (LabelProtocol.CODE_BAD_REQUEST.equals(code)) {
      return "invalid calibration request";
    }
    if (LabelProtocol.CODE_UNAUTHORIZED.equals(code)) {
      return "authentication failed";
    }
    if (LabelProtocol.CODE_UNKNOWN_PRINTER.equals(code)) {
      return "unknown printer profile";
    }
    if (LabelProtocol.CODE_TOO_MANY_LABELS.equals(code)) {
      return "too many labels in request";
    }
    if (LabelProtocol.CODE_PRINTER_UNAVAILABLE.equals(code)) {
      return "printer queue is unavailable";
    }
    if (LabelProtocol.CODE_PRINT_FAILED.equals(code)) {
      return "printer write failed";
    }
    if (LabelProtocol.CODE_QUEUE_FULL.equals(code)) {
      return "printer queue is full";
    }
    if (LabelProtocol.CODE_INTERNAL.equals(code)) {
      return "internal label service error";
    }
    return "calibration error";
  }

  private static String readString(JsonObject obj, String field) {
    JsonElement el = obj.get(field);
    if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
      return null;
    }
    return el.getAsString().trim();
  }

  private static int readInt(JsonObject obj, String field, int fallback) {
    JsonElement el = obj.get(field);
    if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
      return fallback;
    }
    try {
      return el.getAsInt();
    } catch (RuntimeException e) {
      return fallback;
    }
  }

  private static long readLong(JsonObject obj, String field, long fallback) {
    JsonElement el = obj.get(field);
    if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
      return fallback;
    }
    try {
      return el.getAsLong();
    } catch (RuntimeException e) {
      return fallback;
    }
  }

  /** Decision for which profile (if any) to calibrate. */
  public static final class ProfileDecision {
    public enum Action {
      NONE,
      SINGLE,
      CHOOSE
    }

    private final Action action;
    private final String singleProfileId;
    private final List<String> choices;

    ProfileDecision(Action action, String singleProfileId, List<String> choices) {
      this.action = action;
      this.singleProfileId = singleProfileId;
      this.choices = choices;
    }

    public Action action() {
      return action;
    }

    public String singleProfileId() {
      return singleProfileId;
    }

    public List<String> choices() {
      return choices;
    }
  }

  /** Formatted calibration outcome for GUI log and dialog display. */
  public static final class ReplyMessage {
    private final boolean ok;
    private final String code;
    private final String title;
    private final String message;

    private ReplyMessage(boolean ok, String code, String title, String message) {
      this.ok = ok;
      this.code = code;
      this.title = title;
      this.message = message;
    }

    static ReplyMessage ok(String message) {
      return new ReplyMessage(true, null, "Calibration Complete", message);
    }

    static ReplyMessage error(String code, String message) {
      return new ReplyMessage(false, code, "Calibration Failed", message);
    }

    public boolean isOk() {
      return ok;
    }

    public String code() {
      return code;
    }

    public String title() {
      return title;
    }

    public String message() {
      return message;
    }
  }
}
