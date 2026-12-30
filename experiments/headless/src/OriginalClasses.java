import java.lang.instrument.ClassFileTransformer;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;

/** Last observer after PP. Read through the defining code source, never amend the bytes. */
final class OriginalClasses implements ClassFileTransformer {
  private static final Set<String> seen = ConcurrentHashMap.newKeySet();
  private static volatile Throwable failure;

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null || !name.startsWith("org/lwjgl/")) return null;
    try {
      Path source = Path.of(domain.getCodeSource().getLocation().toURI()).normalize();
      if (!(source.equals(Path.of("/lab/set/mikohime/lwjgl.jar"))
          || source.equals(Path.of("/lab/set/mikohime/lwjgl_util.jar"))))
        throw new IllegalStateException("Unexpected source " + source);
      try (var jar = new ZipFile(source.toFile()); var in = jar.getInputStream(jar.getEntry(name + ".class"))) {
        if (cls != null || !Arrays.equals(input, in.readAllBytes()) || !seen.add(name.replace('/', '.')))
          throw new IllegalStateException("Changed or duplicate class " + name);
      }
      System.out.println("[Original] " + name);
    } catch (Throwable t) {
      failure = new IllegalStateException("Cannot verify " + name, t);
      failure.printStackTrace();
    }
    return null;
  }

  static void check() {
    var loaded = Arrays.stream(Backend.inst.getAllLoadedClasses()).map(c -> c.getName())
        .filter(n -> n.startsWith("org.lwjgl.")).toList();
    if (failure != null || seen.isEmpty() || loaded.size() != seen.size() || !seen.containsAll(loaded))
      throw new IllegalStateException("Unexpected LWJGL classes " + loaded, failure);
    Checked.report(loaded.size());
  }

  // The initializer is a marker in the independent VM log after the last simulated step.
  private static final class Checked {
    static void report(int count) {
      System.out.println("[Probe] Original LWJGL class bytes checked=" + count + " stub counters unavailable");
    }
  }
}
