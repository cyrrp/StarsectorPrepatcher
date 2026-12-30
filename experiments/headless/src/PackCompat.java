import static com.starsector.prepatcher.headless.compat.PackCompat.CMU;
import static com.starsector.prepatcher.headless.compat.PackCompat.VOPT;

/** Installation diagnostics for the shared mixed-pack callbacks. */
final class PackCompat {
  static final String DIVISION = com.starsector.prepatcher.headless.compat.PackCompat.DIVISION;

  static byte[] apply(String name, byte[] input) {
    byte[] out = com.starsector.prepatcher.headless.compat.PackCompat.apply(name, input,
        DIVISION.equals(name) && Boolean.getBoolean("noStubs"));
    if (out == null) return null;
    switch (name) {
      case CMU -> System.out.println("[Probe] CMUtils BaseRenderPlugin no GPU lifecycle");
      case DIVISION -> System.out.println("[Probe] PackCompat " + name + " no OpenAL context");
      case VOPT -> System.out.println("[Probe] PackCompat " + name + " no DDS upload sites=2");
      default -> System.out.println("[Probe] PackCompat " + name + " PP field names sites=1");
    }
    return out;
  }
}
