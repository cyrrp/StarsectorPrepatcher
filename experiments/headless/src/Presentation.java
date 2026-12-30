import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListSet;

/** Retain the runner's coverage and failure checks around the shared callbacks. */
final class Presentation implements ClassFileTransformer {
  private static final Set<String> applied = new ConcurrentSkipListSet<>();
  private static volatile Throwable failure;

  static void register(Instrumentation inst) {
    inst.addTransformer(new Presentation());
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("Combat presentation transform failed", failure);
    System.out.println("[Probe] omitted combat drawing in " + applied);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      byte[] output = com.starsector.prepatcher.headless.compat.Presentation.apply(name, input);
      if (output == null) return null;
      applied.add(name);
      return output;
    } catch (RuntimeException | LinkageError e) {
      failure = new IllegalStateException(name, e);
      throw e;
    }
  }
}
