package id.modefashion.printer.label;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.IOException;
import java.io.InputStream;

/**
 * Lazy, thread-safe loader for the bundled DejaVu Sans TrueType fonts.
 *
 * <p>Fonts are loaded on first use rather than inside {@code static {}} initializers so a missing
 * or corrupt font resource or headless AWT font-subsystem failure raises {@link FontLoadException}
 * instead of {@link ExceptionInInitializerError} (which would permanently poison the class).
 */
public final class BundledFonts {
  static final String REGULAR_FONT_RESOURCE = "/fonts/DejaVuSans.ttf";
  static final String BOLD_FONT_RESOURCE = "/fonts/DejaVuSans-Bold.ttf";

  private static final Object LOCK = new Object();
  private static volatile Font regularBase;
  private static volatile Font boldBase;

  private BundledFonts() {}

  /** Returns the cached base regular DejaVu Sans font, loading it lazily on first access. */
  public static Font regular() {
    Font cached = regularBase;
    if (cached != null) {
      return cached;
    }
    synchronized (LOCK) {
      cached = regularBase;
      if (cached == null) {
        cached = loadFontResource(REGULAR_FONT_RESOURCE);
        regularBase = cached;
      }
      return cached;
    }
  }

  /** Returns the cached base bold DejaVu Sans font, loading it lazily on first access. */
  public static Font bold() {
    Font cached = boldBase;
    if (cached != null) {
      return cached;
    }
    synchronized (LOCK) {
      cached = boldBase;
      if (cached == null) {
        cached = loadFontResource(BOLD_FONT_RESOURCE);
        boldBase = cached;
      }
      return cached;
    }
  }

  static Font loadFontResource(String resourcePath) {
    if (resourcePath == null || resourcePath.isEmpty()) {
      throw new FontLoadException("Bundled font resource path must not be empty");
    }
    try (InputStream in = BundledFonts.class.getResourceAsStream(resourcePath)) {
      if (in == null) {
        throw new FontLoadException("Bundled font resource not found: " + resourcePath);
      }
      return Font.createFont(Font.TRUETYPE_FONT, in);
    } catch (FontLoadException e) {
      throw e;
    } catch (FontFormatException e) {
      throw new FontLoadException("Invalid bundled font resource: " + resourcePath, e);
    } catch (IOException e) {
      throw new FontLoadException("Failed to load bundled font resource: " + resourcePath, e);
    } catch (RuntimeException e) {
      throw new FontLoadException("Font subsystem error loading: " + resourcePath, e);
    }
  }

  /** Raised when a bundled TrueType font cannot be loaded or parsed. */
  public static final class FontLoadException extends RuntimeException {
    public FontLoadException(String message) {
      super(message);
    }

    public FontLoadException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
