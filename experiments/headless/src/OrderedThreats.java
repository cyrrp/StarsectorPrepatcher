import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.HashSet;
import java.util.Set;
import com.fs.starfarer.api.combat.ShipAPI;

/** RC10 threat ties use the first entry. Keep the order of the live ship list used by D.super(float). */
public final class OrderedThreats {
  static final String EVALUATOR = "com/fs/starfarer/combat/ai/D";
  static final String SHIELD = "com/fs/starfarer/combat/ai/J";
  private static final String SHIP = "Lcom/fs/starfarer/combat/entities/Ship;";
  private static final String INIT = "(" + SHIP + "Lcom/fs/starfarer/combat/ai/movement/maneuvers/N$o;"
      + "Lcom/fs/starfarer/combat/ai/movement/oOOO;)V";

  static byte[] apply(byte[] input) {
    // The second map (ÓO0000) is only a lookup cache. Leave its implementation intact.
    var result = OrderedMaps.replace(input, EVALUATOR, INIT, 3, "õ00000");
    System.out.println("[Probe] RC10 threats follow ship insertion order");
    return result;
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
                    b.dup2().aload(0).with(ship).invokestatic(ClassDesc.of("OrderedThreats"), "tied",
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
