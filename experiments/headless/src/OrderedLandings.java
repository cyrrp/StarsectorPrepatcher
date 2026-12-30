import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.core.CombatRegistry;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** When the fighter has left the wing roster, RC10 seeds its choice of landing slot once per query. */
public final class OrderedLandings {
  static final String BAY = "com/fs/starfarer/combat/entities/ship/oOOO/C";
  private static final String FIGHTER = "(Lcom/fs/starfarer/api/combat/ShipAPI;)";
  private static boolean reported;

  public static int key(ShipAPI fighter) {
    if (!SimulationRandom.active()) return fighter.hashCode();
    String id = fighter.getId();
    if (id != null && !id.isEmpty()) return id.hashCode();
    // fx_drone has an empty id. Never allocate a simulation id while asking for a position.
    int fallback = CombatRegistry.registeredId(fighter);
    if (fallback == 0 && !reported) {
      reported = true;
      System.out.println("[Landing] Unregistered fighter without id, key=0 type=" + fighter.getClass().getName());
    }
    return fallback;
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(BAY)) throw new IllegalStateException("Expected " + BAY);
    var target = model.methods().stream().filter(m -> m.methodName().equalsString("getLandingLocation")
        && m.methodType().equalsString(FIGHTER + "Lorg/lwjgl/util/vector/Vector2f;")).findFirst().orElseThrow();
    var code = target.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    if (code.size() <= 31 || !call(code.get(14), "java/util/List", "indexOf", "(Ljava/lang/Object;)I")
        || code.get(17).opcode() != Opcode.ICONST_M1 || code.get(18).opcode() != Opcode.IF_ICMPNE
        || !(code.get(19) instanceof NewObjectInstruction n)
        || !n.className().asInternalName().equals("java/util/Random") || code.get(20).opcode() != Opcode.DUP
        || code.get(21).opcode() != Opcode.ALOAD_1 || !call(code.get(22), "java/lang/Object", "hashCode", "()I")
        || !(code.get(23) instanceof ConstantInstruction k) || !Integer.valueOf(1000000).equals(k.constantValue())
        || code.get(24).opcode() != Opcode.IMUL || code.get(25).opcode() != Opcode.I2L
        || !call(code.get(26), "java/util/Random", "<init>", "(J)V")
        || !call(code.get(30), "java/util/Random", "nextInt", "(I)I"))
      throw new IllegalStateException("Unexpected RC10 landing slot selection");
    var output = cf.transformClass(model, ClassTransform.transformingMethodBodies(target::equals, new CodeTransform() {
      int position;
      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof Instruction && position++ == 22)
          b.invokestatic(ClassDesc.of("OrderedLandings"), "key", MethodTypeDesc.ofDescriptor(FIGHTER + "I"));
        else b.with(e);
      }
    }));
    System.out.println("[Probe] RC10 landing slots use fighter ids");
    return output;
  }

  private static boolean call(Instruction instruction, String owner, String name, String descriptor) {
    return instruction instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }
}
