import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Move the two mixed render/simulation methods in VayraMerged 3.3.14 into the active combat tick. */
final class SplinterTick {
  static final String TARGET = "data/scripts/plugins/VayraSplinterPlugin";
  private static final String API = "com/fs/starfarer/api/";
  private static final String ENGINE = API + "combat/CombatEngineAPI";
  private static final String SPRITE = API + "graphics/SpriteAPI";
  private static final String SHIP = "L" + API + "combat/ShipAPI;";
  private static final String HIT = "(Ljava/util/Map;" + SHIP + ")V";
  private static final ClassDesc PLUGIN = ClassDesc.ofInternalName(TARGET);
  private static final ClassDesc EVENTS = ClassDesc.of("SplinterEvents");
  private static final ClassDesc LIST = ClassDesc.of("java.util.List");
  private static final MethodTypeDesc CLEAR = java.lang.constant.ConstantDescs.MTD_void;
  private static final MethodTypeDesc TICK = MethodTypeDesc.ofDescriptor("(F)V");
  private static final MethodTypeDesc ARCS = MethodTypeDesc.ofDescriptor("(" + SHIP + ")V");

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    require(model.thisClass().asInternalName().equals(TARGET));
    Set<String> changed = new HashSet<>();
    byte[] output = cf.transformClass(model, (builder, e) -> {
      if (e instanceof FieldModel field && field.fieldName().equalsString("splinterSprite")) {
        require(field.fieldType().equalsString("L" + SPRITE + ";"));
        changed.add("splinterSprite");
        return;
      }
      if (!(e instanceof MethodModel m)) {
        builder.with(e);
        return;
      }
      String name = m.methodName().stringValue();
      switch (name + m.methodType().stringValue()) {
        case "renderInWorldCoords(L" + API + "combat/ViewportAPI;)V" ->
          builder.withMethodBody("advanceSplinters", TICK, ClassFile.ACC_PRIVATE, b -> moveTimer(m, b));
        case "renderSprite(L" + SPRITE + ";FFFFF" + SHIP + ")V" ->
          builder.withMethodBody("emitArcs", ARCS, ClassFile.ACC_PRIVATE, b -> moveArcs(m, b));
        case "<init>()V", "init(L" + ENGINE + ";)V", "advance(FLjava/util/List;)V", "addData" + HIT ->
          hook(builder, m, name);
        default -> {
          builder.with(m);
          return;
        }
      }
      changed.add(name);
    });
    require(changed.size() == 7);
    return output;
  }

  private static void hook(java.lang.classfile.ClassBuilder builder, MethodModel m, String name) {
    boolean[] sprite = {false};
    int[] returns = {0};
    builder.transformMethod(m, MethodTransform.transformingCode((b, e) -> {
      // Only remove the sprite initializer; retain the list/map initializers and counters.
      if ("<init>".equals(name)) {
        if (call(e, API + "Global", "getSettings")) sprite[0] = true;
        if (sprite[0]) {
          if (e instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
              && f.name().equalsString("splinterSprite")) {
            b.pop(); // receiver of the removed field initializer
            sprite[0] = false;
          }
          return;
        }
      }
      if (e instanceof Instruction i && i.opcode() == Opcode.RETURN) {
        returns[0]++;
        switch (name) {
          case "init" -> {
            for (String list : List.of("splintersToRemove", "arcs", "arcsToRemove")) clear(b, list);
          }
          case "advance" -> {
            // The first return is the original null-engine/paused guard. The second follows projectile handling.
            if (returns[0] == 2) b.aload(0).fload(1).invokespecial(PLUGIN, "advanceSplinters", TICK);
          }
          case "addData" -> b.aload(1).aload(2).invokestatic(EVENTS, "hit", MethodTypeDesc.ofDescriptor(HIT));
        }
      }
      b.with(e);
    }));
    require(!sprite[0] && returns[0] == ("advance".equals(name) ? 2 : 1));
  }

  private static void clear(CodeBuilder b, String list) {
    b.aload(0).getfield(PLUGIN, list, LIST).invokeinterface(LIST, "clear", CLEAR);
  }

  private static void moveTimer(MethodModel m, CodeBuilder b) {
    var code = body(m);
    // Keep the original iteration, per-target max TTL, stacking, explosion and removal logic.
    // Feed the tick amount into the old delta local, skipping the render-time clock and viewport.
    int start = index(code, ENGINE, "getElapsedInLastFrame") + 1;
    while (code.get(start) instanceof LabelTarget) start++;
    require(code.get(start) instanceof Instruction store && store.opcode() == Opcode.FSTORE_2);
    b.aload(0).getfield(PLUGIN, "splinters", LIST).invokeinterface(LIST, "isEmpty", MethodTypeDesc.ofDescriptor("()Z"))
        .ifThen(CodeBuilder::return_).fload(1);
    int render = index(code, TARGET, "renderSprite");
    require(code.get(render - 1) instanceof LoadInstruction ship && ship.slot() == 5);
    int removals = 0, draws = 0;
    for (int i = start; i < code.size(); i++) {
      var e = code.get(i);
      if (e instanceof FieldInstruction f && f.name().equalsString("splinterSprite")) {
        // Stack holds the method receiver followed by the sprite field receiver. Replace all sprite
        // argument reads with the existing ship local, preserving the original per-survivor arc call.
        require(i < render && f.opcode() == Opcode.GETFIELD);
        b.pop().aload(5).invokespecial(PLUGIN, "emitArcs", ARCS);
        i = render;
        draws++;
        continue;
      }
      b.with(e);
      if (call(e, "java/util/Map", "remove")) {
        b.dup().aload(0).getfield(PLUGIN, "targets", ClassDesc.of("java.util.Map")).invokestatic(EVENTS, "removed",
            MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/util/Map;)V"));
        removals++;
      }
    }
    require(draws == 1 && removals == 2);
  }

  // Zero damage/EMP still creates an engine entity. Keep the queue independent of observers.
  // If every new hit explodes immediately, Vayra defers the pending arcs until a surviving
  // splinter (possibly on a different ship). Only that loop or the next battle's init clears them.
  private static void moveArcs(MethodModel m, CodeBuilder b) {
    var code = body(m);
    int start = index(code, SPRITE, "renderAtCenter") + 1;
    require(index(code, ENGINE, "spawnEmpArcPierceShields") > start);
    b.aload(1).astore(7); // original ship argument slot
    for (int i = start; i < code.size(); i++) b.with(code.get(i));
  }

  private static List<CodeElement> body(MethodModel m) {
    var code = m.code().orElseThrow();
    require(code.exceptionHandlers().isEmpty());
    return code.elementList().stream().filter(e -> e instanceof Instruction || e instanceof LabelTarget).toList();
  }

  private static int index(List<CodeElement> code, String owner, String name) {
    int pos = -1;
    for (int i = 0; i < code.size(); i++) {
      if (!call(code.get(i), owner, name)) continue;
      require(pos < 0);
      pos = i;
    }
    require(pos >= 0);
    return pos;
  }

  private static boolean call(CodeElement e, String owner, String name) {
    return e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner) && i.name().equalsString(name);
  }

  private static void require(boolean supported) {
    if (!supported) throw new IllegalStateException("Unexpected Vayra splinter bytecode");
  }
}
