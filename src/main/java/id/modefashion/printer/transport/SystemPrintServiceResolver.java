package id.modefashion.printer.transport;

import java.util.Arrays;
import java.util.Optional;
import java.util.function.Supplier;
import javax.print.DocFlavor;
import javax.print.PrintService;
import javax.print.PrintServiceLookup;
import javax.print.attribute.AttributeSet;

/**
 * Looks up an OS print queue by exact name. Unlike
 * {@link id.modefashion.printer.util.Helper#findPrinterByName}, this never
 * falls back to the system default printer - streaming raw ESC/P or PPLA
 * control bytes at the wrong device can jam it or produce garbage output.
 */
public class SystemPrintServiceResolver implements PrintServiceResolver {

  private final Supplier<PrintService[]> serviceLookup;

  public SystemPrintServiceResolver() {
    this(() -> PrintServiceLookup.lookupPrintServices((DocFlavor) null, (AttributeSet) null));
  }

  SystemPrintServiceResolver(Supplier<PrintService[]> serviceLookup) {
    this.serviceLookup = serviceLookup;
  }

  @Override
  public Optional<PrintService> findByName(String name) {
    if (name == null) {
      return Optional.empty();
    }
    PrintService[] services = serviceLookup.get();
    if (services == null) {
      return Optional.empty();
    }
    return Arrays.stream(services)
        .filter(service -> service != null && service.getName() != null
            && service.getName().trim().equals(name))
        .findFirst();
  }
}
