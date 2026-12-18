package id.modefashion.printer.label;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.apache.commons.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Typed, validated configuration profile for one label printer loaded from the {@code label.*}
 * keys of {@code printer.properties} (spec §5.1).
 *
 * <p>Invalid profiles are reported in {@link LoadResult#invalidProfiles()} and skipped rather than
 * throwing at startup so legacy receipt printing remains unaffected.
 */
public final class LabelPrinterProfile {
  private static final Logger logger = LoggerFactory.getLogger(LabelPrinterProfile.class);

  public static final String DEFAULT_LANGUAGE = "ppla";
  public static final int DEFAULT_DPI = PplaEncoder.DEFAULT_DPI;
  public static final int DEFAULT_ROW_WIDTH_DOTS = LabelGeometry.DEFAULT_ROW_WIDTH_DOTS;
  public static final int DEFAULT_COLUMNS = 2;
  public static final int DEFAULT_BOX_W_DOTS = LabelGeometry.DEFAULT_BOX_W_DOTS;
  public static final int DEFAULT_BOX_H_DOTS = LabelGeometry.DEFAULT_BOX_H_DOTS;
  public static final int DEFAULT_MARGIN_DOTS = LabelGeometry.DEFAULT_MARGIN_DOTS;
  public static final double DEFAULT_LIFT_MM = 1.5;
  public static final char DEFAULT_IMAGE_MODULE = PplaEncoder.DEFAULT_IMAGE_MODULE;
  public static final int DEFAULT_QUEUE_CAPACITY = 20;
  public static final int DEFAULT_MAX_LABELS = 40;

  private static final int[] DEFAULT_COL_X_DOTS = new int[] {16, 368};

  private static final String KEY_PRINTERS = "label.printers";
  private static final String KEY_TOKEN = "label.token";
  private static final String KEY_MAX_LABELS = "label.max.labels";

  private final String id;
  private final String queue;
  private final String language;
  private final int dpi;
  private final int dotsPerMm;
  private final LabelGeometry geometry;
  private final double liftMm;
  private final int liftTenthMm;
  private final char imageModule;
  private final int queueCapacity;

  public LabelPrinterProfile(
      String id,
      String queue,
      String language,
      int dpi,
      LabelGeometry geometry,
      double liftMm,
      char imageModule,
      int queueCapacity) {
    if (id == null || id.trim().isEmpty()) {
      throw new IllegalArgumentException("profile id must not be blank");
    }
    if (queue == null || queue.trim().isEmpty()) {
      throw new IllegalArgumentException("queue must not be blank");
    }
    String normalizedLang = language == null ? "" : language.trim().toLowerCase(Locale.ROOT);
    if (!DEFAULT_LANGUAGE.equals(normalizedLang)) {
      throw new IllegalArgumentException(
          "unsupported language '" + language + "' (only 'ppla' is accepted)");
    }
    if (dpi <= 0) {
      throw new IllegalArgumentException("dpi must be positive, got: " + dpi);
    }
    int resolvedDotsPerMm = resolveDotsPerMm(dpi);
    if (resolvedDotsPerMm <= 0) {
      throw new IllegalArgumentException("dpi too small to represent dots/mm: " + dpi);
    }
    if (geometry == null) {
      throw new IllegalArgumentException("geometry must not be null");
    }
    if ((geometry.getRowWidthDots() & 7) != 0) {
      throw new IllegalArgumentException(
          "row.width.dots must be a multiple of 8, got: " + geometry.getRowWidthDots());
    }
    int resolvedLiftTenthMm = PplaEncoder.mmToMetric(liftMm);
    if (imageModule < 'A' || imageModule > 'Z') {
      throw new IllegalArgumentException(
          "image.module must be a single uppercase letter A..Z, got: " + imageModule);
    }
    if (queueCapacity <= 0) {
      throw new IllegalArgumentException("queue.capacity must be positive, got: " + queueCapacity);
    }

    this.id = id.trim();
    this.queue = queue.trim();
    this.language = normalizedLang;
    this.dpi = dpi;
    this.dotsPerMm = resolvedDotsPerMm;
    this.geometry = geometry;
    this.liftMm = liftMm;
    this.liftTenthMm = resolvedLiftTenthMm;
    this.imageModule = imageModule;
    this.queueCapacity = queueCapacity;
  }

  /**
   * Builds a profile using the hardware-proven Argox OS-214NU defaults for the given id and OS
   * queue name.
   */
  public static LabelPrinterProfile defaults(String id, String queue) {
    return new LabelPrinterProfile(
        id,
        queue,
        DEFAULT_LANGUAGE,
        DEFAULT_DPI,
        LabelGeometry.defaults(),
        DEFAULT_LIFT_MM,
        DEFAULT_IMAGE_MODULE,
        DEFAULT_QUEUE_CAPACITY);
  }

  public String id() {
    return id;
  }

  public String queue() {
    return queue;
  }

  public String language() {
    return language;
  }

  public int dpi() {
    return dpi;
  }

  public int dotsPerMm() {
    return dotsPerMm;
  }

  public LabelGeometry geometry() {
    return geometry;
  }

  public double liftMm() {
    return liftMm;
  }

  public int liftTenthMm() {
    return liftTenthMm;
  }

  public char imageModule() {
    return imageModule;
  }

  public int queueCapacity() {
    return queueCapacity;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof LabelPrinterProfile)) {
      return false;
    }
    LabelPrinterProfile other = (LabelPrinterProfile) o;
    return dpi == other.dpi
        && dotsPerMm == other.dotsPerMm
        && Double.compare(liftMm, other.liftMm) == 0
        && liftTenthMm == other.liftTenthMm
        && imageModule == other.imageModule
        && queueCapacity == other.queueCapacity
        && id.equals(other.id)
        && queue.equals(other.queue)
        && language.equals(other.language)
        && geometry.equals(other.geometry);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        id,
        queue,
        language,
        dpi,
        dotsPerMm,
        geometry,
        liftMm,
        liftTenthMm,
        imageModule,
        queueCapacity);
  }

  @Override
  public String toString() {
    return "LabelPrinterProfile{"
        + "id='" + id + '\''
        + ", queue='" + queue + '\''
        + ", language='" + language + '\''
        + ", dpi=" + dpi
        + ", geometry=" + geometry
        + ", liftMm=" + liftMm
        + ", liftTenthMm=" + liftTenthMm
        + ", imageModule=" + imageModule
        + ", queueCapacity=" + queueCapacity
        + '}';
  }

  /** Loads global {@code label.*} settings and all declared profiles from a Commons Configuration. */
  public static LoadResult load(Configuration config) {
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    return loadFromSource(new CommonsSource(config));
  }

  /** Loads global {@code label.*} settings and all declared profiles from {@link Properties}. */
  public static LoadResult load(Properties properties) {
    if (properties == null) {
      throw new IllegalArgumentException("properties must not be null");
    }
    return loadFromSource(new PropertiesSource(properties));
  }

  private static LoadResult loadFromSource(PropertySource source) {
    String rawToken = source.getRawString(KEY_TOKEN);
    String token = rawToken == null ? "" : rawToken.trim();

    int maxLabels = DEFAULT_MAX_LABELS;
    if (source.containsKey(KEY_MAX_LABELS)) {
      String rawMax = source.getRawString(KEY_MAX_LABELS);
      try {
        int parsed = parsePositiveInt(KEY_MAX_LABELS, rawMax);
        maxLabels = parsed;
      } catch (IllegalArgumentException e) {
        logger.warn(
            "Invalid {} value; falling back to default {}: {}",
            KEY_MAX_LABELS,
            DEFAULT_MAX_LABELS,
            e.getMessage());
      }
    }

    List<String> printerIds = parseCommaList(source.getRawTokens(KEY_PRINTERS));
    Set<String> seen = new LinkedHashSet<String>();
    Map<String, LabelPrinterProfile> valid = new LinkedHashMap<String, LabelPrinterProfile>();
    List<InvalidProfile> invalid = new ArrayList<InvalidProfile>();

    for (String id : printerIds) {
      if (!seen.add(id)) {
        continue;
      }
      try {
        LabelPrinterProfile profile = loadSingleProfile(source, id);
        valid.put(profile.id(), profile);
      } catch (IllegalArgumentException e) {
        String reason = e.getMessage() == null ? "invalid profile configuration" : e.getMessage();
        logger.warn("Skipping invalid label printer profile '{}': {}", id, reason);
        invalid.add(new InvalidProfile(id, reason));
      }
    }

    return new LoadResult(valid, invalid, token, maxLabels);
  }

  private static LabelPrinterProfile loadSingleProfile(PropertySource source, String id) {
    String prefix = "label." + id + ".";

    String queueKey = prefix + "queue";
    String queue = source.getRawString(queueKey);
    if (queue == null || queue.trim().isEmpty()) {
      throw new IllegalArgumentException("missing required property " + queueKey);
    }

    String langKey = prefix + "language";
    String language = DEFAULT_LANGUAGE;
    if (source.containsKey(langKey)) {
      String rawLang = source.getRawString(langKey);
      if (rawLang == null || rawLang.trim().isEmpty()) {
        throw new IllegalArgumentException(langKey + " must not be blank");
      }
      language = rawLang.trim().toLowerCase(Locale.ROOT);
      if (!DEFAULT_LANGUAGE.equals(language)) {
        throw new IllegalArgumentException(
            "unsupported " + langKey + " '" + rawLang.trim() + "' (only 'ppla' is accepted)");
      }
    }

    int dpi = readPositiveInt(source, prefix + "dpi", DEFAULT_DPI);
    if (resolveDotsPerMm(dpi) <= 0) {
      throw new IllegalArgumentException(
          prefix + "dpi (" + dpi + ") is too small to represent dots/mm");
    }

    int rowWidthDots = readPositiveInt(source, prefix + "row.width.dots", DEFAULT_ROW_WIDTH_DOTS);
    if ((rowWidthDots & 7) != 0) {
      throw new IllegalArgumentException(
          prefix + "row.width.dots must be a multiple of 8, got " + rowWidthDots);
    }

    int columns = readPositiveInt(source, prefix + "columns", DEFAULT_COLUMNS);

    String colXKey = prefix + "col.x.dots";
    int[] colXDots;
    if (source.containsKey(colXKey)) {
      List<String> tokens = parseCommaList(source.getRawTokens(colXKey));
      if (tokens.isEmpty()) {
        throw new IllegalArgumentException(colXKey + " must not be empty");
      }
      colXDots = new int[tokens.size()];
      for (int i = 0; i < tokens.size(); i++) {
        colXDots[i] = parseNonNegativeInt(colXKey, tokens.get(i));
      }
    } else {
      colXDots = DEFAULT_COL_X_DOTS.clone();
    }
    if (colXDots.length != columns) {
      throw new IllegalArgumentException(
          colXKey
              + " count ("
              + colXDots.length
              + ") does not match "
              + prefix
              + "columns ("
              + columns
              + ")");
    }

    int boxWDots = readPositiveInt(source, prefix + "box.w.dots", DEFAULT_BOX_W_DOTS);
    int boxHDots = readPositiveInt(source, prefix + "box.h.dots", DEFAULT_BOX_H_DOTS);
    int marginDots = readNonNegativeInt(source, prefix + "margin.dots", DEFAULT_MARGIN_DOTS);

    LabelGeometry geometry =
        new LabelGeometry(rowWidthDots, boxHDots, colXDots, boxWDots, boxHDots, marginDots);

    double liftMm = readNonNegativeDouble(source, prefix + "lift.mm", DEFAULT_LIFT_MM);
    // Validate PPLA metric coordinate range (0..9999 tenth-mm).
    PplaEncoder.mmToMetric(liftMm);

    char imageModule = readImageModule(source, prefix + "image.module", DEFAULT_IMAGE_MODULE);
    int queueCapacity =
        readPositiveInt(source, prefix + "queue.capacity", DEFAULT_QUEUE_CAPACITY);

    return new LabelPrinterProfile(
        id, queue.trim(), language, dpi, geometry, liftMm, imageModule, queueCapacity);
  }

  private static int resolveDotsPerMm(int dpi) {
    return (dpi == PplaEncoder.DEFAULT_DPI)
        ? PplaEncoder.DEFAULT_DOTS_PER_MM
        : (int) Math.rint(dpi / 25.4);
  }

  private static int readPositiveInt(PropertySource source, String key, int defaultValue) {
    if (!source.containsKey(key)) {
      return defaultValue;
    }
    return parsePositiveInt(key, source.getRawString(key));
  }

  private static int readNonNegativeInt(PropertySource source, String key, int defaultValue) {
    if (!source.containsKey(key)) {
      return defaultValue;
    }
    return parseNonNegativeInt(key, source.getRawString(key));
  }

  private static double readNonNegativeDouble(
      PropertySource source, String key, double defaultValue) {
    if (!source.containsKey(key)) {
      return defaultValue;
    }
    String raw = source.getRawString(key);
    if (raw == null || raw.trim().isEmpty()) {
      throw new IllegalArgumentException(key + " must not be blank");
    }
    double val;
    try {
      val = Double.parseDouble(raw.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(key + " must be a number, got '" + raw.trim() + "'");
    }
    if (Double.isNaN(val) || Double.isInfinite(val) || val < 0.0) {
      throw new IllegalArgumentException(key + " must be finite and >= 0, got " + raw.trim());
    }
    return val;
  }

  private static char readImageModule(PropertySource source, String key, char defaultValue) {
    if (!source.containsKey(key)) {
      return defaultValue;
    }
    String raw = source.getRawString(key);
    if (raw == null || raw.trim().isEmpty()) {
      throw new IllegalArgumentException(key + " must not be blank");
    }
    String trimmed = raw.trim();
    if (trimmed.length() != 1 || trimmed.charAt(0) < 'A' || trimmed.charAt(0) > 'Z') {
      throw new IllegalArgumentException(
          key + " must be a single uppercase letter A..Z, got '" + trimmed + "'");
    }
    return trimmed.charAt(0);
  }

  private static int parsePositiveInt(String key, String raw) {
    int value = parseInt(key, raw);
    if (value <= 0) {
      throw new IllegalArgumentException(key + " must be > 0, got " + value);
    }
    return value;
  }

  private static int parseNonNegativeInt(String key, String raw) {
    int value = parseInt(key, raw);
    if (value < 0) {
      throw new IllegalArgumentException(key + " must be >= 0, got " + value);
    }
    return value;
  }

  private static int parseInt(String key, String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      throw new IllegalArgumentException(key + " must not be blank");
    }
    try {
      return Integer.parseInt(raw.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(key + " must be an integer, got '" + raw.trim() + "'");
    }
  }

  private static List<String> parseCommaList(List<String> rawTokens) {
    if (rawTokens == null || rawTokens.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> out = new ArrayList<String>();
    for (String token : rawTokens) {
      if (token == null) {
        continue;
      }
      String[] parts = token.split(",");
      for (String part : parts) {
        String trimmed = part.trim();
        if (!trimmed.isEmpty()) {
          out.add(trimmed);
        }
      }
    }
    return out;
  }

  /** Describes one skipped profile and why it failed validation. */
  public static final class InvalidProfile {
    private final String profileId;
    private final String reason;

    public InvalidProfile(String profileId, String reason) {
      this.profileId = profileId;
      this.reason = reason;
    }

    public String profileId() {
      return profileId;
    }

    public String reason() {
      return reason;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) {
        return true;
      }
      if (!(o instanceof InvalidProfile)) {
        return false;
      }
      InvalidProfile other = (InvalidProfile) o;
      return Objects.equals(profileId, other.profileId) && Objects.equals(reason, other.reason);
    }

    @Override
    public int hashCode() {
      return Objects.hash(profileId, reason);
    }

    @Override
    public String toString() {
      return "InvalidProfile{profileId='" + profileId + "', reason='" + reason + "'}";
    }
  }

  /** Result of loading {@code label.*} properties: valid profiles, skipped profiles, and globals. */
  public static final class LoadResult {
    private final Map<String, LabelPrinterProfile> profiles;
    private final List<InvalidProfile> invalidProfiles;
    private final String token;
    private final int maxLabels;

    public LoadResult(
        Map<String, LabelPrinterProfile> profiles,
        List<InvalidProfile> invalidProfiles,
        String token,
        int maxLabels) {
      if (profiles == null) {
        throw new IllegalArgumentException("profiles must not be null");
      }
      if (invalidProfiles == null) {
        throw new IllegalArgumentException("invalidProfiles must not be null");
      }
      if (maxLabels < 1) {
        throw new IllegalArgumentException("maxLabels must be >= 1, got " + maxLabels);
      }
      this.profiles =
          Collections.unmodifiableMap(new LinkedHashMap<String, LabelPrinterProfile>(profiles));
      this.invalidProfiles =
          Collections.unmodifiableList(new ArrayList<InvalidProfile>(invalidProfiles));
      this.token = token == null ? "" : token;
      this.maxLabels = maxLabels;
    }

    public Map<String, LabelPrinterProfile> profiles() {
      return profiles;
    }

    public LabelPrinterProfile profile(String id) {
      return profiles.get(id);
    }

    public List<InvalidProfile> invalidProfiles() {
      return invalidProfiles;
    }

    public String token() {
      return token;
    }

    public boolean hasToken() {
      return !token.isEmpty();
    }

    public int maxLabels() {
      return maxLabels;
    }

    @Override
    public String toString() {
      // Never include the shared token value in logs or string representations.
      return "LoadResult{"
          + "profiles=" + profiles.keySet()
          + ", invalidProfiles=" + invalidProfiles
          + ", maxLabels=" + maxLabels
          + ", tokenConfigured=" + (!token.isEmpty())
          + '}';
    }
  }

  private interface PropertySource {
    boolean containsKey(String key);

    String getRawString(String key);

    List<String> getRawTokens(String key);
  }

  private static final class CommonsSource implements PropertySource {
    private final Configuration config;

    CommonsSource(Configuration config) {
      this.config = config;
    }

    @Override
    public boolean containsKey(String key) {
      return config.containsKey(key);
    }

    @Override
    public String getRawString(String key) {
      if (!config.containsKey(key)) {
        return null;
      }
      // Preserve commas when Commons Configuration has list-delimiter parsing enabled.
      Object raw = config.getProperty(key);
      if (raw == null) {
        return null;
      }
      if (raw instanceof List<?>) {
        List<?> list = (List<?>) raw;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
          if (i > 0) {
            sb.append(',');
          }
          Object elem = list.get(i);
          if (elem != null) {
            sb.append(elem.toString());
          }
        }
        return sb.toString();
      }
      return raw.toString();
    }

    @Override
    public List<String> getRawTokens(String key) {
      if (!config.containsKey(key)) {
        return Collections.emptyList();
      }
      String[] values = config.getStringArray(key);
      if (values == null || values.length == 0) {
        return Collections.emptyList();
      }
      List<String> out = new ArrayList<String>(values.length);
      for (String v : values) {
        if (v != null) {
          out.add(v);
        }
      }
      return out;
    }
  }

  private static final class PropertiesSource implements PropertySource {
    private final Properties properties;

    PropertiesSource(Properties properties) {
      this.properties = properties;
    }

    @Override
    public boolean containsKey(String key) {
      return properties.containsKey(key);
    }

    @Override
    public String getRawString(String key) {
      return properties.getProperty(key);
    }

    @Override
    public List<String> getRawTokens(String key) {
      String value = properties.getProperty(key);
      if (value == null) {
        return Collections.emptyList();
      }
      return Collections.singletonList(value);
    }
  }
}
