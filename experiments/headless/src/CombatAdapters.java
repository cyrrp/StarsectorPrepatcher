import com.starsector.prepatcher.headless.compat.MixedCallbacks;
import com.starsector.prepatcher.headless.compat.ModCallbacks;
import com.starsector.prepatcher.headless.compat.PackCompat;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListSet;

/** Audit combat adapters. Only the mixed scenario requires both of its callbacks to load. */
final class CombatAdapters implements ClassFileTransformer {
  static final String SYSTEM = MixedCallbacks.SYSTEM;
  static final String WEAPON = MixedCallbacks.WEAPON;
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();
  private static final Set<String> drawing = new ConcurrentSkipListSet<>();
  private static volatile Throwable failure;
  private final boolean original = Boolean.getBoolean("noStubs");

  static void report(boolean requireBoth) {
    if (failure != null) throw new IllegalStateException("Combat adapter failed", failure);
    if (requireBoth && installed.size() != 2)
      throw new IllegalStateException("Mixed callbacks installed: " + installed);
  }

  static void reportDrawing() {
    report(false);
    System.out.println("[Probe] omitted combat drawing in " + drawing);
  }

  private static void record(ModCallbacks group, String name) {
    switch (group) {
      case MIXED -> {
        installed.add(name);
        System.out.println("[Probe] mixed callback " + name);
      }
      case SOLACE -> System.out.println("[Probe] Solace advance installed " + name);
      case HIGGS -> System.out.println("[Probe] Higgs anchor update installed " + name);
      case PACK -> System.out.println("[Probe] " + switch (name) {
        case PackCompat.CMU -> "CMUtils BaseRenderPlugin no GPU lifecycle";
        case PackCompat.DIVISION -> "PackCompat " + name + " no OpenAL context";
        case PackCompat.VOPT -> "PackCompat " + name + " no DDS upload sites=2";
        default -> "PackCompat " + name + " PP field names sites=1";
      });
      case DRAWING -> drawing.add(name);
    }
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      return ModCallbacks.apply(name, input, original, CombatAdapters::record);
    } catch (RuntimeException | LinkageError problem) {
      if (failure == null) failure = new IllegalStateException(name, problem);
      throw problem;
    }
  }
}
