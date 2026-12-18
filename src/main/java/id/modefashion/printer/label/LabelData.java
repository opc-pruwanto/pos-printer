package id.modefashion.printer.label;

import java.util.Objects;

/**
 * Immutable data transfer object for one menu-item sticker label (protocol v1).
 */
public final class LabelData {
  private final String station;
  private final String time;
  private final String orderRef;
  private final String itemName;
  private final String unit;
  private final String guest;
  private final String note;

  /**
   * Creates a new immutable {@link LabelData}.
   *
   * @param station  optional station label (e.g. "BAR"); may be {@code null}
   * @param time     optional formatted date/time (e.g. "17 Dec 2026 19:04"); may be {@code null}
   * @param orderRef optional order reference (e.g. "Meja A"); may be {@code null}
   * @param itemName required item display name; must not be {@code null} or blank
   * @param unit     required portion marker (e.g. "1/3"); must not be {@code null} or blank
   * @param guest    optional guest name; may be {@code null}
   * @param note     optional item note; may be {@code null}
   */
  public LabelData(
      String station,
      String time,
      String orderRef,
      String itemName,
      String unit,
      String guest,
      String note) {
    if (itemName == null || itemName.trim().isEmpty()) {
      throw new IllegalArgumentException("itemName must not be null or blank");
    }
    if (unit == null || unit.trim().isEmpty()) {
      throw new IllegalArgumentException("unit must not be null or blank");
    }
    this.station = station;
    this.time = time;
    this.orderRef = orderRef;
    this.itemName = itemName;
    this.unit = unit;
    this.guest = guest;
    this.note = note;
  }

  public String getStation() {
    return station;
  }

  public String getTime() {
    return time;
  }

  public String getOrderRef() {
    return orderRef;
  }

  public String getItemName() {
    return itemName;
  }

  public String getUnit() {
    return unit;
  }

  public String getGuest() {
    return guest;
  }

  public String getNote() {
    return note;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof LabelData)) {
      return false;
    }
    LabelData other = (LabelData) o;
    return Objects.equals(station, other.station)
        && Objects.equals(time, other.time)
        && Objects.equals(orderRef, other.orderRef)
        && Objects.equals(itemName, other.itemName)
        && Objects.equals(unit, other.unit)
        && Objects.equals(guest, other.guest)
        && Objects.equals(note, other.note);
  }

  @Override
  public int hashCode() {
    return Objects.hash(station, time, orderRef, itemName, unit, guest, note);
  }

  @Override
  public String toString() {
    return "LabelData{"
        + "station='" + station + '\''
        + ", time='" + time + '\''
        + ", orderRef='" + orderRef + '\''
        + ", itemName='" + itemName + '\''
        + ", unit='" + unit + '\''
        + ", guest='" + guest + '\''
        + ", note='" + note + '\''
        + '}';
  }
}
