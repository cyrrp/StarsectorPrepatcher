package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.ShipAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.function.Consumer;

/** Stable RC10 deployment, contact, threat and landing choices on the simulation thread. */
public final class CombatOrder {
  public static final String MISSION = "com/fs/starfarer/title/C/for";
  public static final String RESERVES = "com/fs/starfarer/combat/ai/admiral/G";
  public static final String CONTACTS = "com/fs/starfarer/combat/E/super/oo" + "O".repeat(254);
  public static final String EVALUATOR = "com/fs/starfarer/combat/ai/D";
  public static final String BAY = "com/fs/starfarer/combat/entities/ship/oOOO/C";
  private static final String FIGHTER = "(Lcom/fs/starfarer/api/combat/ShipAPI;)";
  private static final String THREAT_INIT = "(Lcom/fs/starfarer/combat/entities/Ship;"
      + "Lcom/fs/starfarer/combat/ai/movement/maneuvers/N$o;Lcom/fs/starfarer/combat/ai/movement/oOOO;)V";
  private static final ClassDesc ORDERED = ClassDesc.of("java.util.LinkedHashMap");
  private static final ClassDesc SELF = CombatOrder.class.describeConstable().orElseThrow();

  private CombatOrder() {}

  public static byte[] apply(String name, byte[] input) {
    return apply(name, input, SELF);
  }

  /** A host with a separate simulation lifetime can supply its own static landingKey(ShipAPI). */
  public static byte[] apply(String name, byte[] input, ClassDesc landingOwner) {
    // The mission loader assigns admiral timers in values() order.
    if (MISSION.equals(name)) {
      var standalone = replace(input, name, "()V", 15, "return");
      return replace(standalone, name, "(Lcom/fs/starfarer/title/C/N;)V", 15, "return");
    }
    if (RESERVES.equals(name)) return reserves(input);
    // Time-accelerated ships reapply impulses to all touching bodies in keySet order.
    if (CONTACTS.equals(name)) return replace(input, name, "()V", 8, "class");
    // Ties use the first entry. The second map (ÓO0000) is only a lookup cache.
    if (EVALUATOR.equals(name)) return replace(input, name, THREAT_INIT, 3, "õ00000");
    if (BAY.equals(name)) return landing(input, landingOwner);
    return null;
  }

  private static byte[] replace(byte[] input, String owner, String descriptor, int start, String field) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(owner)) throw new IllegalStateException("Expected " + owner);
    var ctor = model.methods().stream()
        .filter(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString(descriptor)).findFirst()
        .orElseThrow();
    var code = ctor.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    if (code.size() < start + 4 || !(code.get(start) instanceof NewObjectInstruction n)
        || !n.className().asInternalName().equals("java/util/HashMap") || code.get(start + 1).opcode() != Opcode.DUP
        || !(code.get(start + 2) instanceof InvokeInstruction init) || init.opcode() != Opcode.INVOKESPECIAL
        || !init.owner().asInternalName().equals("java/util/HashMap") || !init.name().equalsString("<init>")
        || !init.type().equalsString("()V") || !(code.get(start + 3) instanceof FieldInstruction f)
        || f.opcode() != Opcode.PUTFIELD || !f.owner().asInternalName().equals(owner) || !f.name().equalsString(field)
        || !f.type().equalsString("Ljava/util/Map;"))
      throw new IllegalStateException("Unexpected RC10 map in " + owner + "." + field);
    return allocate(cf, model, ctor, start, ORDERED, init);
  }

  // Both pursuit and regular deployment shuffle a copy of this filtered reserve.
  private static byte[] reserves(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var method = model.methods().stream().filter(m -> m.methodName().equalsString("oÔO000")
        && m.methodType().equalsString("()Ljava/util/Set;")).findFirst().orElseThrow();
    var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    if (!model.thisClass().asInternalName().equals(RESERVES) || code.size() < 7
        || !(code.get(0) instanceof NewObjectInstruction allocation)
        || !allocation.className().asInternalName().equals("java/util/HashSet") || code.get(1).opcode() != Opcode.DUP
        || !(code.get(2) instanceof InvokeInstruction init) || init.opcode() != Opcode.INVOKESPECIAL
        || !init.owner().equals(allocation.className()) || !init.name().equalsString("<init>")
        || !init.type().equalsString("()V") || code.get(3).opcode() != Opcode.ASTORE_1
        || !(code.get(6) instanceof InvokeInstruction read) || !read.name().equalsString("getReserves")
        || !read.owner().asInternalName().equals("com/fs/starfarer/combat/CombatFleetManager")
        || !read.type().equalsString("()Ljava/util/Set;"))
      throw new IllegalStateException("Unexpected RC10 reserve selection");
    return allocate(cf, model, method, 0, ClassDesc.of("java.util.LinkedHashSet"), init);
  }

  private static byte[] allocate(ClassFile cf, ClassModel model, MethodModel method, int start, ClassDesc ordered,
      InvokeInstruction init) {
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m.equals(method), new CodeTransform() {
      int position;
      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        int index = e instanceof Instruction ? position++ : -1;
        if (index == start) b.new_(ordered);
        else if (index == start + 2) b.invokespecial(ordered, "<init>", init.typeSymbol());
        else b.with(e);
      }
    }));
  }

  public static int landingKey(ShipAPI fighter) {
    return landingKey(fighter, CombatRegistry.onOwnerThread(), null);
  }

  /** Retain the game's own hash outside simulation. A lookup must never issue an ID. */
  public static int landingKey(ShipAPI fighter, boolean active, Consumer<ShipAPI> missing) {
    if (!active) return fighter.hashCode();
    String id = fighter.getId();
    if (id != null && !id.isEmpty()) return id.hashCode();
    int fallback = CombatRegistry.registeredId(fighter);
    if (fallback == 0 && missing != null) missing.accept(fighter);
    return fallback;
  }

  // When the fighter has left the wing roster, RC10 seeds its choice of landing slot once per query.
  private static byte[] landing(byte[] input, ClassDesc landingOwner) {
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
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(target::equals, new CodeTransform() {
      int position;
      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof Instruction && position++ == 22)
          b.invokestatic(landingOwner, "landingKey", MethodTypeDesc.ofDescriptor(FIGHTER + "I"));
        else b.with(e);
      }
    }));
  }

  private static boolean call(Instruction instruction, String owner, String name, String descriptor) {
    return instruction instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }
}
