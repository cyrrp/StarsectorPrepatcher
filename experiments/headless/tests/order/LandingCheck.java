import com.starsector.prepatcher.headless.core.CombatOrder;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import java.lang.instrument.*;
import java.util.Random;

/** Invoke the landing choice from the final engine bytes with supplied wing index and size. */
final class LandingCheck {
  private static byte[] loaded;

  static void capture(Instrumentation inst) {
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (CombatOrder.BAY.equals(name)) loaded = input;
        return null;
      }
    });
  }

  static void run() throws Exception {
    Class.forName(CombatOrder.BAY.replace('/', '.'), false, LandingCheck.class.getClassLoader())
        .getDeclaredMethods();
    var choose = CoreOrderCheck.choice(loaded);
    if ((int) choose.invoke(null, -1, CoreOrderCheck.fighter("id", 42), 6) != pick(42))
      throw new AssertionError("Inactive");
    SimulationRandom.start(42);
    long state = SimulationRandom.fingerprint();
    var blank = CoreOrderCheck.fighter("", 77);
    if (OrderProbe.landingKey(blank) != 0) throw new AssertionError("No active registry");
    try (var effects = CombatRegistry.open()) {
      var missing = CoreOrderCheck.fighter(null, 99);
      effects.register(java.util.List.of(blank, missing));
      if (OrderProbe.landingKey(blank) != 1 || OrderProbe.landingKey(missing) != 2
          || OrderProbe.landingKey(CoreOrderCheck.fighter(null, 0)) != 0)
        throw new AssertionError("Missing id");
      int[] counts = new int[6];
      var ids = SimulationRandomStream.named(314259195, "ID");
      for (int i = 0; i < 4096; i++) {
        String id = ids.entityId().toString();
        int expected = pick(id.hashCode());
        for (int hash : new int[]{i, ~i}) {
          var ship = CoreOrderCheck.fighter(id, hash);
          if ((int) choose.invoke(null, -1, ship, 6) != expected || (int) choose.invoke(null, i % 6, ship, 6) != i % 6)
            throw new AssertionError(id);
        }
        counts[expected]++;
      }
      for (int n : counts) if (n < 550 || n > 820) throw new AssertionError("Landing bias");
      System.out.println("Landing check " + java.util.Arrays.toString(counts));
    }
    if (OrderProbe.landingKey(blank) != 0 || state != SimulationRandom.fingerprint())
      throw new AssertionError("Leaked state or combat draw");
    SimulationRandom.report();
  }

  private static int pick(int hash) {
    return new Random(hash * 1_000_000).nextInt(6);
  }
}
