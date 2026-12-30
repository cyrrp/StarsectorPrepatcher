import com.starsector.prepatcher.headless.compat.MixedCallbacks;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Record the two callbacks installed by the shared combat adapter. */
final class CombatAdapters implements ClassFileTransformer {
  static final String SYSTEM = MixedCallbacks.SYSTEM;
  static final String WEAPON = MixedCallbacks.WEAPON;
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();
  private static volatile Throwable failure;

  static void report(boolean requireBoth) {
    if (failure != null || requireBoth && installed.size() != 2)
      throw new IllegalStateException("Mixed callbacks installed: " + installed, failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    try {
      byte[] updated = MixedCallbacks.apply(name, input);
      if (updated == null) return null;
      installed.add(name);
      System.out.println("[Probe] mixed callback " + name);
      return updated;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      throw problem;
    }
  }
}
