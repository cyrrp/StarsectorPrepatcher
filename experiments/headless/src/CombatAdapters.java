import com.starsector.prepatcher.headless.compat.Higgs;
import com.starsector.prepatcher.headless.compat.MixedCallbacks;
import com.starsector.prepatcher.headless.compat.Solace;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Audit combat adapters. Only the mixed scenario requires both of its callbacks to load. */
final class CombatAdapters implements ClassFileTransformer {
  static final String SYSTEM = MixedCallbacks.SYSTEM;
  static final String WEAPON = MixedCallbacks.WEAPON;
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();
  private static volatile Throwable failure;

  static void report(boolean requireBoth) {
    if (failure != null) throw new IllegalStateException("Combat adapter failed", failure);
    if (requireBoth && installed.size() != 2)
      throw new IllegalStateException("Mixed callbacks installed: " + installed);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      byte[] updated = MixedCallbacks.apply(name, input);
      if (updated != null) {
        installed.add(name);
        System.out.println("[Probe] mixed callback " + name);
        return updated;
      }
      updated = Solace.apply(name, input);
      if (updated != null) {
        System.out.println("[Probe] Solace advance installed " + name);
        return updated;
      }
      updated = Higgs.apply(name, input);
      if (updated != null) System.out.println("[Probe] Higgs anchor update installed " + name);
      return updated;
    } catch (RuntimeException | LinkageError problem) {
      if (failure == null) failure = new IllegalStateException(name, problem);
      throw problem;
    }
  }
}
