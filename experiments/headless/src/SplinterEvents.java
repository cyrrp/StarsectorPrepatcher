import com.starsector.prepatcher.headless.CombatEvent.Splinter;
import com.starsector.prepatcher.headless.CombatEvent.Splinter.*;
import com.fs.starfarer.api.combat.ShipAPI;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Events are consumed on the simulation thread. Resolve ship identity before publishing to a viewer. */
public final class SplinterEvents implements ClassFileTransformer {
  private static ToIntFunction<ShipAPI> identify;
  private static volatile Consumer<Splinter> listener;
  private static volatile Throwable failure;
  private static volatile boolean installed;

  static void identifyWith(ToIntFunction<ShipAPI> authority) {
    identify = authority;
  }

  public static void observe(Consumer<Splinter> observer) {
    listener = observer;
  }

  public static void hit(Map<String, Object> data, ShipAPI ship) {
    com.starsector.prepatcher.headless.compat.DelayedDamage.worldHit();
    var sink = listener;
    if (sink == null) return;
    // The engine assigns identity on addition, even before the first post-step enumeration.
    int source = identify.applyAsInt(ship);
    sink.accept(new Hit(source, (float) data.get("relativex"), (float) data.get("relativey"), (float) data.get("width"),
        (float) data.get("height"), (float) data.get("relativeangle"), (float) data.get("ttl")));
  }

  public static void removed(Object target, Map<?, ?> remaining) {
    var sink = listener;
    if (sink == null || target == null) return;
    // The plugin groups by ship identity. There can be several entries for one ship.
    for (var ship : remaining.values()) if (ship == target) return;
    sink.accept(new Drop(identify.applyAsInt((ShipAPI) target)));
  }

  static void register(Instrumentation inst) {
    inst.addTransformer(new SplinterEvents());
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("Vayra splinter transform failed", failure);
    if (installed) System.out.println("[Probe] Vayra splinters advanced in simulation");
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!SplinterTick.TARGET.equals(name)) return null;
    try {
      byte[] output = SplinterTick.apply(input);
      installed = true;
      return output;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      throw problem;
    }
  }
}
