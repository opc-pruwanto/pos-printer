package id.modefashion.printer.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import org.apache.commons.configuration.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Typed, validated configuration profile for one 80 mm document printer loaded from the
 * {@code document.*} keys of {@code printer.properties}.
 *
 * <p>The protocol v1 token is shared with the label path ({@code label.token}) so the operator
 * configures a single {@code PRINTER_TOKEN} for the monitor. Invalid profiles are reported in
 * {@link LoadResult#invalidProfiles()} and skipped so label and legacy printing remain unaffected.
 */
public final class DocumentPrinterProfile {
  private static final Logger logger = LoggerFactory.getLogger(DocumentPrinterProfile.class);

  public static final int DEFAULT_QUEUE_CAPACITY = 20;
  public static final int DEFAULT_MAX_LINES = 500;

  private static final String KEY_PRINTERS = "document.printers";
  private static final String KEY_TOKEN = "label.token";
  private static final String KEY_MAX_LINES = "document.max.lines";
  private static final int MAX_PROFILE_ID_LENGTH = 64;

  private final String id;
  private final String queue;
  private final int queueCapacity;

  public DocumentPrinterProfile(String id, String queue, int queueCapacity) {
    if (id == null || id.trim().isEmpty()) {
      throw new IllegalArgumentException("profile id must not be blank");
    }
    String trimmedId = id.trim();
    if (trimmedId.length() > MAX_PROFILE_ID_LENGTH || containsControlChar(trimmedId)) {
      throw new IllegalArgumentException(
          "profile id must be a printable string of 1 to " + MAX_PROFILE_ID_LENGTH + " chars");
    }
    if (queue == null || queue.trim().isEmpty()) {
      throw new IllegalArgumentException("queue must not be blank");
    }
    if (containsControlChar(queue)) {
      throw new IllegalArgumentException("queue must not contain control characters");
    }
    if (queueCapacity <= 0) {
      throw new IllegalArgumentException("queue.capacity must be positive, got: " + queueCapacity);
    }
    this.id = trimmedId;
    this.queue = queue.trim();
    this.queueCapacity = queueCapacity;
  }

  public String id() {
    return id;
  }

  public String queue() {
    return queue;
  }

  public int queueCapacity() {
    return queueCapacity;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof DocumentPrinterProfile)) {
      return false;
    }
    DocumentPrinterProfile other = (DocumentPrinterProfile) o;
    return queueCapacity == other.queueCapacity
        && id.equals(other.id)
        && queue.equals(other.queue);
  }

  @Override
  public int hashCode() {
    return Objects.hash(id, queue, queueCapacity);
  }

  @Override
  public String toString() {
    return "DocumentPrinterProfile{"
        + "id='" + id + '\''
        + ", queue='" + queue + '\''
        + ", queueCapacity=" + queueCapacity
        + '}';
  }

  /** Loads global document settings and all declared profiles from a Commons Configuration. */
  public static LoadResult load(Configuration config) {
    if (config == null) {
      throw new IllegalArgumentException("config must not be null");
    }
    return loadFromSource(new CommonsSource(config));
  }

  /** Loads global document settings and all declared profiles from {@link Properties}. */
  public static LoadResult load(Properties properties) {
    if (properties == null) {
      throw new IllegalArgumentException("properties must not be null");
    }
    return loadFromSource(new PropertiesSource(properties));
  }

  private static LoadResult loadFromSource(PropertySource source) {
    String rawToken = source.getRawString(KEY_TOKEN);
    String token = rawToken == null ? "" : rawToken.trim();

    int maxLines = DEFAULT_MAX_LINES;
    if (source.containsKey(KEY_MAX_LINES)) {
      String rawMax = source.getRawString(KEY_MAX_LINES);
      try {
        maxLines = parsePositiveInt(KEY_MAX_LINES, rawMax);
      } catch (IllegalArgumentException e) {
        logger.warn(
            "Invalid {} value; falling back to default {}: {}",
            KEY_MAX_LINES,
            DEFAULT_MAX_LINES,
            e.getMessage());
      }
    }

    List<String> printerIds = parseCommaList(source.getRawTokens(KEY_PRINTERS));
    Set<String> seen = new LinkedHashSet<String>();
    Map<String, DocumentPrinterProfile> valid =
        new LinkedHashMap<String, DocumentPrinterProfile>();
    List<InvalidProfile> invalid = new ArrayList<InvalidProfile>();

    for (String id : printerIds) {
      if (!seen.add(id)) {
        continue;
      }
      try {
        DocumentPrinterProfile profile = loadSingleProfile(source, id);
        valid.put(profile.id(), profile);
      } catch (IllegalArgumentException e) {
        String reason = e.getMessage() == null ? "invalid profile configuration" : e.getMessage();
        logger.warn("Skipping invalid document printer profile '{}': {}", id, reason);
        invalid.add(new InvalidProfile(id, reason));
      }
    }

    return new LoadResult(valid, invalid, token, maxLines);
  }

  private static DocumentPrinterProfile loadSingleProfile(PropertySource source, String id) {
    String prefix = "document." + id + ".";
    String queueKey = prefix + "queue";
    String queue = source.getRawString(queueKey);
    if (queue == null || queue.trim().isEmpty()) {
      throw new IllegalArgumentException("missing required property " + queueKey);
    }
    int queueCapacity =
        readPositiveInt(source, prefix + "queue.capacity", DEFAULT_QUEUE_CAPACITY);
    return new DocumentPrinterProfile(id, queue, queueCapacity);
  }

  private static int readPositiveInt(PropertySource source, String key, int defaultValue) {
    if (!source.containsKey(key)) {
      return defaultValue;
    }
    return parsePositiveInt(key, source.getRawString(key));
  }

  private static int parsePositiveInt(String key, String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      throw new IllegalArgumentException(key + " must not be blank");
    }
    int value;
    try {
      value = Integer.parseInt(raw.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(key + " must be an integer, got: " + raw.trim());
    }
    if (value <= 0) {
      throw new IllegalArgumentException(key + " must be positive, got: " + value);
    }
    return value;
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

  private static boolean containsControlChar(String value) {
    for (int i = 0; i < value.length(); i++) {
      if (Character.isISOControl(value.charAt(i))) {
        return true;
      }
    }
    return false;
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
  }

  /** Result of loading document profile configuration. */
  public static final class LoadResult {
    private final Map<String, DocumentPrinterProfile> profiles;
    private final List<InvalidProfile> invalidProfiles;
    private final String token;
    private final int maxLines;

    public LoadResult(
        Map<String, DocumentPrinterProfile> profiles,
        List<InvalidProfile> invalidProfiles,
        String token,
        int maxLines) {
      Map<String, DocumentPrinterProfile> copy =
          new LinkedHashMap<String, DocumentPrinterProfile>();
      if (profiles != null) {
        copy.putAll(profiles);
      }
      List<InvalidProfile> invalidCopy = new ArrayList<InvalidProfile>();
      if (invalidProfiles != null) {
        invalidCopy.addAll(invalidProfiles);
      }
      this.profiles = Collections.unmodifiableMap(copy);
      this.invalidProfiles = Collections.unmodifiableList(invalidCopy);
      this.token = token == null ? "" : token.trim();
      this.maxLines = maxLines;
    }

    public static LoadResult empty() {
      return new LoadResult(
          Collections.<String, DocumentPrinterProfile>emptyMap(),
          Collections.<InvalidProfile>emptyList(),
          "",
          DEFAULT_MAX_LINES);
    }

    public Map<String, DocumentPrinterProfile> profiles() {
      return profiles;
    }

    public List<InvalidProfile> invalidProfiles() {
      return invalidProfiles;
    }

    /** Returns the shared protocol v1 token; callers must never log this value. */
    public String token() {
      return token;
    }

    public boolean hasToken() {
      return !token.isEmpty();
    }

    public int maxLines() {
      return maxLines;
    }

    public boolean hasPrintablePrinter() {
      return !profiles.isEmpty();
    }

    @Override
    public String toString() {
      return "LoadResult{"
          + "profiles=" + profiles.keySet()
          + ", invalidProfiles=" + invalidProfiles.size()
          + ", maxLines=" + maxLines
          + ", tokenConfigured=" + hasToken()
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
