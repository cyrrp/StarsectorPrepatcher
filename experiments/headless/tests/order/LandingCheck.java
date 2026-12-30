import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.CombatEffects;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.lang.reflect.Proxy;
import java.util.Random;

/** Invoke the landing choice from the final engine bytes with supplied wing index and size. */
final class LandingCheck {
  private static byte[] loaded;

  static void capture(Instrumentation inst) {
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (OrderedLandings.BAY.equals(name)) loaded = input;
        return null;
      }
    });
  }

  private static ShipAPI fighter(String id, int hash) {
    return (ShipAPI) Proxy.newProxyInstance(LandingCheck.class.getClassLoader(), new Class<?>[]{ShipAPI.class},
        (p, method, args) -> switch (method.getName()) {
          case "getId" -> id;
          case "hashCode" -> hash;
          default -> throw new AssertionError(method);
        });
  }

  static void run() throws Exception {
    Class.forName(OrderedLandings.BAY.replace('/', '.'), false, LandingCheck.class.getClassLoader())
        .getDeclaredMethods();
    var cf = ClassFile.of();
    var code = cf.parse(loaded).methods().stream().filter(m -> m.methodName().equalsString("getLandingLocation"))
        .findFirst().orElseThrow().code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    var desc = MethodTypeDesc.ofDescriptor("(ILcom/fs/starfarer/api/combat/ShipAPI;I)I");
    var bytes = cf.build(ClassDesc.of("BayChoice"),
        c -> c.withMethodBody("choose", desc, ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, b -> {
          // Same local slots as C. Provide indexOf and getNumFighters without loading a battle.
          var end = b.newLabel();
          b.iload(0).with(code.get(15)).with(code.get(16)).with(code.get(17)).if_icmpne(end);
          code.subList(19, 27).forEach(b::with);
          b.iload(2).with(code.get(30)).with(code.get(31)).labelBinding(end).iload(3).ireturn();
        }));
    var choose = java.lang.invoke.MethodHandles.lookup().defineClass(bytes).getMethod("choose", int.class,
        ShipAPI.class, int.class);
    if ((int) choose.invoke(null, -1, fighter("id", 42), 6) != pick(42)) throw new AssertionError("Inactive");
    SimulationRandom.start(42);
    long state = SimulationRandom.fingerprint();
    var blank = fighter("", 77);
    if (OrderedLandings.key(blank) != 0) throw new AssertionError("No active registry");
    try (var effects = new CombatEffects(new CombatSeeds(42, 0))) {
      var missing = fighter(null, 99);
      effects.register(java.util.List.of(blank, missing));
      if (OrderedLandings.key(blank) != 1 || OrderedLandings.key(missing) != 2
          || OrderedLandings.key(fighter(null, 0)) != 0)
        throw new AssertionError("Missing id");
      int[] counts = new int[6];
      var ids = SimulationRandomStream.named(314259195, "ID");
      for (int i = 0; i < 4096; i++) {
        String id = ids.entityId().toString();
        int expected = pick(id.hashCode());
        for (int hash : new int[]{i, ~i}) {
          var ship = fighter(id, hash);
          if ((int) choose.invoke(null, -1, ship, 6) != expected || (int) choose.invoke(null, i % 6, ship, 6) != i % 6)
            throw new AssertionError(id);
        }
        counts[expected]++;
      }
      for (int n : counts) if (n < 550 || n > 820) throw new AssertionError("Landing bias");
      System.out.println("Landing check " + java.util.Arrays.toString(counts));
    }
    if (OrderedLandings.key(blank) != 0 || state != SimulationRandom.fingerprint())
      throw new AssertionError("Leaked state or combat draw");
    SimulationRandom.report();
  }

  private static int pick(int hash) {
    return new Random(hash * 1_000_000).nextInt(6);
  }
}
