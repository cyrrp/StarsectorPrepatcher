import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;

/** Keep registration order in selected combat registries. */
final class OrderedMaps {
  static final String MISSION = "com/fs/starfarer/title/C/for";
  static final String CONTACTS = "com/fs/starfarer/combat/E/super/oo" + "O".repeat(254);

  private static final ClassDesc ORDERED = ClassDesc.of("java.util.LinkedHashMap");

  // Both entry points must select the same order for deployments, contacts, bays and threats.
  static byte[] combatOrder(String name, byte[] input) {
    if (MISSION.equals(name)) return fleets(input);
    if (CONTACTS.equals(name)) return contacts(input);
    if (OrderedLandings.BAY.equals(name)) return OrderedLandings.apply(input);
    if (OrderedThreats.EVALUATOR.equals(name)) return OrderedThreats.apply(input);
    if (OrderedThreats.SHIELD.equals(name) && Boolean.getBoolean("traceStreams")) return OrderedThreats.trace(input);
    return null;
  }

  // Both scripted missions and CampaignState.startBattle construct this loader. Its load()
  // visits the registry in values() order, assigning the admiral timers in that order.
  static byte[] fleets(byte[] input) {
    byte[] output = replace(input, MISSION, "()V", 15, "return");
    System.out.println("[Probe] RC10 mission fleets follow insertion order");
    return output;
  }

  // Time-accelerated ships reapply impulses to all touching bodies in keySet order.
  static byte[] contacts(byte[] input) {
    byte[] output = replace(input, CONTACTS, "()V", 8, "class");
    System.out.println("[Probe] RC10 simultaneous contacts follow insertion order");
    return output;
  }

  static byte[] replace(byte[] input, String owner, String descriptor, int start, String field) {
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
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m.equals(ctor), new CodeTransform() {
      int position;
      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        int index = e instanceof Instruction ? position++ : -1;
        if (index == start) b.new_(ORDERED);
        else if (index == start + 2) b.invokespecial(ORDERED, "<init>", init.typeSymbol());
        else b.with(e);
      }
    }));
  }
}
