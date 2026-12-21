package id.modefashion.printer.document;

/** Fully rendered ESC/POS bytes plus the number of printed text rows for one document job. */
public final class EncodedDocument {
  private final byte[] bytes;
  private final int rows;

  public EncodedDocument(byte[] bytes, int rows) {
    if (bytes == null) {
      throw new IllegalArgumentException("bytes must not be null");
    }
    if (rows < 0) {
      throw new IllegalArgumentException("rows must be >= 0, got " + rows);
    }
    this.bytes = bytes.clone();
    this.rows = rows;
  }

  /** Returns a defensive copy of the complete ESC/POS byte stream for all copies. */
  public byte[] bytes() {
    return bytes.clone();
  }

  public int length() {
    return bytes.length;
  }

  public int rows() {
    return rows;
  }
}
