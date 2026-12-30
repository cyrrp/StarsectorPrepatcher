import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import com.starsector.prepatcher.headless.core.RayCells;
import com.starsector.prepatcher.headless.core.ShipRegistration;
import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.util.EnumSet;
import java.util.List;

/** Run RC10 addObject -> executeAdds -> new with both HUD settings, PP name repair and RNG hooks. */
final class RegistrationCheck {
  static final class Fixture {
    static byte[] engineBytes;

    static byte[] prepare(String name, byte[] input) {
      boolean engine = ShipRegistration.TARGET.equals(name);
      if (!engine && !name.equals("com/fs/starfarer/combat/entities/Ship")) return input;
      if (engine) {
        input = TickBoundary.apply(name, input);
        engineBytes = input;
      }
      var cf = ClassFile.of();
      var model = cf.parse(input);
      // Skip graphics/settings. Keep the actual engine queues, repository and renderer lists.
      return cf.transformClass(model, ClassTransform.transformingMethods((mb, e) -> {
        if (!(e instanceof CodeModel code)) {
          mb.with(e);
          return;
        }
        var method = code.parent().orElseThrow().methodName().stringValue();
        if (method.equals("<clinit>")) mb.withCode(CodeBuilder::return_);
        else if (method.equals("<init>")) mb.withCode(b -> {
          if (!engine) b.aload(0).invokespecial(model.superclass().orElseThrow().asSymbol(), "<init>",
              MethodTypeDesc.ofDescriptor("()V"));
          else for (var op : code) {
            b.with(op);
            if (op instanceof FieldInstruction f && f.name().equalsString("ôÓ0000")) break;
          }
          b.return_();
        });
        else mb.with(e);
      }));
    }
  }

  private static final class Reinforcement extends Ship {
    int seen;
    Reinforcement() { super(null, null, false, null, null, null); }
    @Override public void init() {}
    @Override public EnumSet<CombatEngineLayers> getActiveLayers() { return EnumSet.noneOf(CombatEngineLayers.class); }
    @Override public void applyEffectsAfterShipAddedToCombatEngine() { seen = CombatRegistry.registeredId(this); }
  }

  // This process can create exact RC10 ships and mod subclasses without a graphics context.
  private static void cellOrder() {
    var actual = new RayCells.Cell();
    var expected = new java.util.ArrayList<>();
    var rng = new java.util.Random(1221);
    Object[] keys = {new Ship(null, null, false, null, null, null), new Ship(null, null, false, null, null, null),
        new Reinforcement(), null, new Object()};
    Object key = keys[0];
    for (int i = 0; i < 20000; i++) {
      if (rng.nextInt(4) == 0) key = keys[rng.nextInt(keys.length)];
      if (rng.nextBoolean()) {
        actual.add(key);
        expected.add(key);
      } else if (actual.remove(key) != expected.remove(key)) throw new AssertionError("Removal at " + i);
      if (!expected.equals(actual)) throw new AssertionError("Cell order at " + i);
    }
  }

  public static void main(String[] args) throws Exception {
    SimulationRandom.resources(List.of());
    var ctor = CombatEngine.class.getDeclaredConstructor();
    ctor.setAccessible(true);
    var engine = ctor.newInstance();
    boolean hud = Boolean.getBoolean("noHudChecks");
    var cf = ClassFile.of();
    var bytes = com.starsector.prepatcher.agent.RepairFixture.apply(ShipRegistration.TARGET, Fixture.engineBytes);
    if (TickBoundary.failure != null) throw new AssertionError(TickBoundary.failure);
    var errors = cf.verify(bytes);
    if (!errors.isEmpty()) throw new AssertionError(errors.getFirst());
    int keys = 0;
    for (var m : cf.parse(bytes).methods()) if (m.methodName().equalsString("advance"))
      for (var e : m.code().orElseThrow()) if (e instanceof InvokeInstruction i
          && i.owner().asInternalName().equals("org/lwjgl/input/Keyboard") && i.name().equalsString("isKeyDown"))
        keys++;
    if (keys != (hud ? 2 : 3)) throw new AssertionError("Unexpected keyboard queries " + keys);
    try {
      ShipRegistration.apply(bytes);
      throw new AssertionError("Duplicate registration accepted");
    } catch (IllegalStateException expected) {}
    try (var registry = CombatRegistry.open()) {
      var a = new Reinforcement();
      var b = new Reinforcement();
      engine.addObject(a);
      engine.executeAdds();
      engine.addObject(b);
      if (registry.knownId(b) != 0) throw new AssertionError("Registered before insertion");
      engine.executeAdds();
      if (a.seen != 1 || b.seen != 2 || registry.id(a) != 1 || registry.id(b) != 2)
        throw new AssertionError("Missing or late registration");
    }
    cellOrder();
    SimulationRandomCalls.INSTANCE.check();
    System.out.println("PASS registration before hullmods, noHudChecks=" + hud);
  }
}
