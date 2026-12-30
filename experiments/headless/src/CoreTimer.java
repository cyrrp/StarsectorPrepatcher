import com.starsector.prepatcher.headless.core.StartupDevice;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Installation audit for the runner's original LWJGL profile. */
final class CoreTimer {
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();

  static void record(String name) {
    if (!installed.add(name)) throw new IllegalStateException("Duplicate RC10 timer class " + name);
    System.out.println("[CoreTimer] " + name);
  }

  static void check() {
    boolean combat = "combat".equals(System.getProperty("mode")) || Boolean.getBoolean("encounter");
    if (!installed.contains(StartupDevice.GRAPHICS) || combat && !installed.equals(StartupDevice.TIMERS))
      throw new IllegalStateException("Missing RC10 timer site " + installed);
  }
}
