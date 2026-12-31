import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.core.CombatOrder;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.HashSet;
import java.util.Set;

import static com.starsector.prepatcher.headless.core.CombatOrder.EVALUATOR;

/** Shared diagnostics for the headless driver and the rendering reference. */
public final class OrderProbe {
  static final String SHIELD = "com/fs/starfarer/combat/ai/J";
  private static final String SHIP = "Lcom/fs/starfarer/combat/entities/Ship;";
  private static final ClassDesc HERE = ClassDesc.of("OrderProbe");
  private static boolean reported;

  static byte[] apply(String name, byte[] input) {
    if (SHIELD.equals(name) && Boolean.getBoolean("traceStreams")) return trace(input);
    var out = CombatOrder.apply(name, input, HERE);
    if (out != null) {
      if (CombatOrder.MISSION.equals(name)) System.out.println("[Probe] RC10 mission fleets follow insertion order");
      else if (CombatOrder.RESERVES.equals(name)) System.out.println("[Probe] RC10 reserve order preserved before shuffle");
      else if (CombatOrder.CONTACTS.equals(name))
        System.out.println("[Probe] RC10 simultaneous contacts follow insertion order");
      else if (EVALUATOR.equals(name)) System.out.println("[Probe] RC10 threats follow ship insertion order");
      else if (CombatOrder.BAY.equals(name)) System.out.println("[Probe] RC10 landing slots use fighter ids");
    }
    return out;
  }

  public static int landingKey(ShipAPI fighter) {
    return CombatOrder.landingKey(fighter, SimulationRandom.active(), OrderProbe::missing);
  }

  private static void missing(ShipAPI fighter) {
    if (!reported) {
      reported = true;
      System.out.println("[Landing] Unregistered fighter without id, key=0 type=" + fighter.getClass().getName());
    }
  }

  private static final Set<String> seen = new HashSet<>();

  public static void tied(float candidate, float best, ShipAPI ship) {
    if (candidate != best || best <= 0f || !SimulationRandom.active()) return;
    var hull = ship.getHullSpec().getHullId();
    if (seen.add(hull)) System.out.println("[ShieldTie] hull=" + hull + " threat=" + candidate);
  }

  /** Observe the score comparison in J's omni shield pass, keeping both values on the stack. */
  static byte[] trace(byte[] input) {
    var cf = ClassFile.of();
    int[] matches = {0};
    String vector = "Lorg/lwjgl/util/vector/Vector2f;";
    var result = cf.transformClass(cf.parse(input),
        ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("super")
                && m.methodType().equalsString("(FL" + EVALUATOR + ";" + vector + vector + SHIP + ")V"),
            new CodeTransform() {
              FieldInstruction ship;
              boolean score, best;
              @Override
              public void accept(CodeBuilder b, CodeElement e) {
                if (e instanceof Instruction i) {
                  if (i instanceof FieldInstruction field && field.opcode() == Opcode.GETFIELD
                      && field.owner().asInternalName().equals(SHIELD) && field.type().equalsString(SHIP))
                    ship = field;
                  if (best && i.opcode() == Opcode.FCMPL && ship != null) {
                    matches[0]++;
                    b.dup2().aload(0).with(ship).invokestatic(HERE, "tied",
                        MethodTypeDesc.ofDescriptor("(FFLcom/fs/starfarer/api/combat/ShipAPI;)V"));
                  }
                  best = score && i instanceof LoadInstruction load && load.slot() == 19;
                  score = i instanceof InvokeInstruction call && call.owner().asInternalName().equals(EVALUATOR + "$Oo")
                      && call.name().equalsString("null") && call.type().equalsString("()F");
                }
                b.with(e);
              }
            }));
    if (matches[0] != 1) throw new IllegalStateException("Unknown omni shield threat comparison");
    return result;
  }
}
