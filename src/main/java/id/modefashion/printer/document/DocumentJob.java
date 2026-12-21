package id.modefashion.printer.document;

import java.util.Objects;

/** Validated protocol v1 document job ready to be queued for one printer profile. */
public final class DocumentJob {
  private final String jobId;
  private final String printerId;
  private final DocumentData document;

  public DocumentJob(String jobId, String printerId, DocumentData document) {
    if (jobId == null || jobId.trim().isEmpty()) {
      throw new IllegalArgumentException("jobId must not be blank");
    }
    if (printerId == null || printerId.trim().isEmpty()) {
      throw new IllegalArgumentException("printerId must not be blank");
    }
    if (document == null) {
      throw new IllegalArgumentException("document must not be null");
    }
    this.jobId = jobId;
    this.printerId = printerId;
    this.document = document;
  }

  public String jobId() {
    return jobId;
  }

  public String printerId() {
    return printerId;
  }

  public DocumentData document() {
    return document;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof DocumentJob)) {
      return false;
    }
    DocumentJob other = (DocumentJob) o;
    return jobId.equals(other.jobId)
        && printerId.equals(other.printerId)
        && document.equals(other.document);
  }

  @Override
  public int hashCode() {
    return Objects.hash(jobId, printerId, document);
  }

  @Override
  public String toString() {
    // Omit line text so receipt/customer content never lands in logs.
    return "DocumentJob{"
        + "jobId='" + jobId + '\''
        + ", printerId='" + printerId + '\''
        + ", kind=" + document.kind()
        + ", lines=" + document.lines().size()
        + ", copies=" + document.copies()
        + '}';
  }
}
