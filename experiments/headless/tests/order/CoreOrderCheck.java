import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.core.CombatOrder;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.util.List;

/** Only the standalone library and RC10. Do not initialize any game classes. */
final class CoreOrderCheck {
  static ShipAPI fighter(String id, int hash) {
    return (ShipAPI) Proxy.newProxyInstance(CoreOrderCheck.class.getClassLoader(), new Class<?>[]{ShipAPI.class},
        (p, method, args) -> switch (method.getName()) {
          case "getId" -> id;
          case "hashCode" -> hash;
          default -> throw new AssertionError(method);
        });
  }

  static java.lang.reflect.Method choice(byte[] loaded) throws Exception {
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
    return java.lang.invoke.MethodHandles.lookup().defineClass(bytes).getMethod("choose", int.class,
        ShipAPI.class, int.class);
  }

  public static void main(String[] args) throws Exception {
    if (CombatOrder.apply(null, new byte[0]) != null || CombatOrder.apply("com/fs/starfarer/combat/ai/J", null) != null)
      throw new AssertionError("Unexpected target");
    for (String name : List.of(CombatOrder.MISSION, CombatOrder.RESERVES, CombatOrder.CONTACTS,
        CombatOrder.EVALUATOR, CombatOrder.BAY)) {
      try (var in = CoreOrderCheck.class.getResourceAsStream("/" + name + ".class")) {
        var out = CombatOrder.apply(name, in.readAllBytes());
        if (name.equals(CombatOrder.BAY)) landing(out);
        try {
          CombatOrder.apply(name, out);
          throw new AssertionError("Reapplied " + name);
        } catch (IllegalStateException expected) {
          String message = name.equals(CombatOrder.BAY) ? "Unexpected RC10 landing"
              : name.equals(CombatOrder.RESERVES) ? "Unexpected RC10 reserve" : "Unexpected RC10 map";
          if (!expected.getMessage().contains(message)) throw expected;
        }
      }
    }
    System.out.println("PASS standalone RC10 order and landing key lifetime");
  }

  private static void landing(byte[] out) throws Exception {
    var choose = choice(out);
    var fighter = fighter("", 77);
    if (CombatOrder.landingKey(fighter) != 77) throw new AssertionError("Inactive");
    try (var registry = CombatRegistry.open()) {
      if (CombatOrder.landingKey(fighter) != 0 || registry.knownId(fighter) != 0)
        throw new AssertionError("Registered during lookup");
      registry.register(List.of(fighter));
      if (CombatOrder.landingKey(fighter) != 1 || CombatOrder.landingKey(fighter("ship", 17)) != "ship".hashCode()
          || (int) choose.invoke(null, -1, fighter, 6) != new java.util.Random(1_000_000L).nextInt(6))
        throw new AssertionError("Wrong landing key");
      var inactive = new java.util.concurrent.FutureTask<>(() -> CombatOrder.landingKey(fighter));
      Thread.ofPlatform().start(inactive);
      if (inactive.get() != 77) throw new AssertionError("Wrong thread");
    }
    if (CombatOrder.landingKey(fighter) != 77) throw new AssertionError("Leaked registry");
  }
}
