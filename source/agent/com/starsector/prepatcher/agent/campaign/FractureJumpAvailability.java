package com.starsector.prepatcher.agent.campaign;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Only isUsable consumes the well as a null test. All subclasses retain virtual nearest-well dispatch. */
public final class FractureJumpAvailability implements StructuredPatch<FractureJumpAvailability.Plan> {
  public static final String TARGET = "com/fs/starfarer/api/impl/campaign/abilities/FractureJumpAbility";
  private static final String API = "com/fs/starfarer/api/campaign/";
  private static final String WELL = API + "NascentGravityWellAPI";
  private static final String FLEET = API + "CampaignFleetAPI";
  private static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String DESC = "(F)L" + WELL + ";";
  private static final String NEAREST = "getNearestWell";
  private static final String FIRST = "smo$firstAvailableWell";

  record Plan(ClassNode owner, MethodInsnNode site) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) throw mismatch("expected FractureJumpAbility");
    long helpers = node.methods.stream().filter(m -> FIRST.equals(m.name)).count();
    if (helpers > 1) throw mismatch("duplicate first well helper");
    boolean installed = helpers == 1;
    requireCount("first well calls", countCalls(node, -1, TARGET, FIRST, null), installed ? 1 : 0);
    requireShape(node, scan(false));
    var site = availabilitySite(requireMethod(node, "isUsable", "()Z"), installed);
    if (!installed) return Match.plan(new Plan(node, site));
    requireShape(node, scan(true));
    return Match.alreadyApplied("fracture jump availability and subclass dispatch verified");
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.owner.methods.add(scan(true));
    plan.site.name = FIRST;
    plan.site.setOpcode(INVOKESPECIAL);
    PatchReport report = new PatchReport();
    report.add("fractureJumpAvailability", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch("fracture jump availability missing");
  }

  private static MethodInsnNode availabilitySite(MethodNode m, boolean installed) {
    String label = "isUsable well query";
    if (m.access != ACC_PUBLIC) throw mismatch(label + " access changed");
    requireCount(label, countCalls(m, -1, TARGET, NEAREST, DESC), installed ? 0 : 1);
    var site = only(calls(m, -1, TARGET, installed ? FIRST : NEAREST, DESC), label);
    if (site.itf || site.getOpcode() != (installed ? INVOKESPECIAL : INVOKEVIRTUAL)) throw mismatch(label);
    var distance = previousMeaningful(site);
    requireField(distance, GETSTATIC, TARGET, "NASCENT_JUMP_DIST", "F", label);
    var receiver = previousMeaningful(distance);
    requireVar(receiver, ALOAD, 0, label);
    var test = requireJump(nextMeaningful(site), IFNULL, label);
    var yes = nextMeaningful(test);
    var ret = nextMeaningful(yes);
    if (yes == null || yes.getOpcode() != ICONST_1 || ret == null || ret.getOpcode() != IRETURN
        || nextMeaningful(ret) == null || nextMeaningful(test.label) != nextMeaningful(ret)
        || hasExternalControlFlowEntry(m, receiver, ret)) throw mismatch(label + " null test changed");
    // The shared entry check permits jumps to its first instruction. Cover the receiver too.
    var before = previousMeaningful(receiver);
    if (before == null || hasExternalControlFlowEntry(m, before, receiver)
        || (before instanceof JumpInsnNode j && nextMeaningful(j.label) == receiver)) {
      throw mismatch(label + " unexpected entry");
    }
    for (var i = before.getNext(); i != ret; i = i.getNext()) {
      if (i instanceof FrameNode) throw mismatch(label + " unexpected stack map");
    }
    var frames = sourceFrames(TARGET, m);
    if (frameBefore(m, site, frames).getStackSize() != 2
        || !sourceIsLocal(receiverSource(m, site, frames), ALOAD, 0)
        || requireSourceField(argumentSource(m, site, frames, 0), GETSTATIC, TARGET, "F", label) != distance) {
      throw mismatch(label + " inputs changed");
    }
    return site;
  }

  // One description for the unmodified public search and the private first-match search.
  private static Code scan(boolean first) {
    Code c = new Code(first ? ACC_PRIVATE | ACC_SYNTHETIC : ACC_PUBLIC, first ? FIRST : NEAREST, DESC);
    if (first) {
      LabelNode exact = new LabelNode();
      c.var(ALOAD, 0);
      c.call(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;");
      c.visitLdcInsn(Type.getObjectType(TARGET));
      c.jump(IF_ACMPEQ, exact);
      c.var(ALOAD, 0);
      c.var(FLOAD, 1);
      c.call(INVOKEVIRTUAL, TARGET, NEAREST, DESC);
      c.ops(ARETURN);
      c.mark(exact, F_SAME);
    }
    c.var(ALOAD, 0);
    c.call(INVOKEVIRTUAL, TARGET, "getFleet", "()L" + FLEET + ";");
    c.var(ASTORE, 2);
    c.var(ALOAD, 2);
    c.nullExit(IFNONNULL, FLEET);
    c.var(ALOAD, 2);
    c.call(INVOKEINTERFACE, FLEET, "isInHyperspace", "()Z");
    c.nullExit(IFNE);
    c.visitLdcInsn(Float.MAX_VALUE);
    c.var(FSTORE, 3);
    c.ops(ACONST_NULL);
    c.var(ASTORE, 4);
    c.var(ALOAD, 2);
    c.call(INVOKEINTERFACE, FLEET, "getContainingLocation", "()L" + API + "LocationAPI;");
    c.visitLdcInsn(Type.getObjectType(WELL));
    c.call(INVOKEINTERFACE, API + "LocationAPI", "getEntities", "(Ljava/lang/Class;)Ljava/util/List;");
    c.var(ASTORE, 5);
    c.var(ALOAD, 5);
    c.call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    c.var(ASTORE, 7);
    LabelNode body = new LabelNode(), advance = new LabelNode(), inRange = new LabelNode();
    Object[] loop = {TARGET, FLOAT, FLEET, FLOAT, WELL, "java/util/List", TOP, "java/util/Iterator"};
    c.jump(GOTO, advance);
    c.mark(body, F_FULL, loop);
    c.var(ALOAD, 7);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;");
    c.var(ASTORE, 6);
    c.var(ALOAD, 6);
    c.visitTypeInsn(CHECKCAST, WELL);
    c.var(ASTORE, 8);
    c.var(ALOAD, 8);
    c.call(INVOKEINTERFACE, WELL, "getLocation", "()" + VECTOR);
    c.var(ALOAD, 2);
    c.call(INVOKEINTERFACE, FLEET, "getLocation", "()" + VECTOR);
    c.call(INVOKESTATIC, "com/fs/starfarer/api/util/Misc", first ? "getDistanceSq" : "getDistance",
        "(" + VECTOR + VECTOR + ")F");
    c.var(FSTORE, 9);
    c.var(FLOAD, 9);
    c.var(ALOAD, 8);
    c.call(INVOKEINTERFACE, WELL, "getRadius", "()F");
    c.var(ALOAD, 2);
    c.call(INVOKEINTERFACE, FLEET, "getRadius", "()F");
    c.ops(FADD);
    if (first) {
      // (|r| + |limit|)^2 <= 2*(r*r + limit*limit). Double the bound for rounding and
      // cover square underflow. Unordered comparisons still take the exact RC10 sqrt path.
      c.ops(DUP);
      c.var(FSTORE, 10);
      c.ops(DUP, FMUL);
      c.var(FLOAD, 1);
      c.ops(DUP, FMUL);
      c.visitLdcInsn(Float.MIN_NORMAL);
      c.ops(FADD, FADD);
      c.visitLdcInsn(4f);
      c.ops(FMUL, FCMPL);
      c.jump(IFGT, advance);
      c.var(FLOAD, 9);
      c.ops(F2D);
      c.call(INVOKESTATIC, "java/lang/Math", "sqrt", "(D)D");
      c.ops(D2F);
      c.var(FLOAD, 10);
    }
    c.ops(FSUB);
    c.var(FSTORE, 9);
    c.var(FLOAD, 9);
    c.var(FLOAD, 1);
    c.ops(FCMPL);
    c.jump(IFLE, inRange);
    c.jump(GOTO, advance);
    c.mark(inRange, F_FULL, TARGET, FLOAT, FLEET, FLOAT, WELL, "java/util/List", "java/lang/Object",
        "java/util/Iterator", WELL, FLOAT);
    c.var(FLOAD, 9);
    c.var(FLOAD, 3);
    c.ops(FCMPG);
    c.jump(IFGE, advance);
    if (first) {
      c.var(ALOAD, 8);
      c.ops(ARETURN);
    } else {
      c.var(FLOAD, 9);
      c.var(FSTORE, 3);
      c.var(ALOAD, 8);
      c.var(ASTORE, 4);
    }
    c.mark(advance, F_FULL, loop);
    c.var(ALOAD, 7);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
    c.jump(IFNE, body);
    c.var(ALOAD, 4);
    c.ops(ARETURN);
    c.visitMaxs(4, 11);
    return c;
  }

  private static void requireShape(ClassNode owner, Code expected) {
    var actual = requireMethod(owner, expected.name, expected.desc);
    if (actual.access != expected.access || !actual.tryCatchBlocks.isEmpty()
        || !shape(actual).equals(shape(expected))) throw mismatch(expected.name + " instructions or frames changed");
  }

  // Keep branch destinations and every stack map, independent of debug labels and line numbers.
  private static List<Object> shape(MethodNode method) {
    List<Object> code = new ArrayList<>();
    var instructions = meaningfulInstructions(method);
    for (var i : method.instructions) {
      if (i instanceof LabelNode || i instanceof LineNumberNode) continue;
      code.add(i.getOpcode());
      if (i instanceof VarInsnNode v) code.add(v.var);
      else if (i instanceof MethodInsnNode m) code.add(List.of(m.owner, m.name, m.desc, m.itf));
      else if (i instanceof FieldInsnNode f) code.add(List.of(f.owner, f.name, f.desc));
      else if (i instanceof TypeInsnNode t) code.add(t.desc);
      else if (i instanceof LdcInsnNode l) code.add(l.cst);
      else if (i instanceof JumpInsnNode j) code.add(instructions.indexOf(nextMeaningful(j.label)));
      else if (i instanceof FrameNode f) {
        code.add(f.type);
        code.add(f.local);
        code.add(f.stack);
      } else if (!(i instanceof InsnNode)) throw mismatch(method.name + " unexpected instruction");
    }
    return code;
  }

  private static final class Code extends MethodNode {
    Code(int access, String name, String desc) { super(ASM9, access, name, desc, null, null); }
    void var(int op, int slot) { visitVarInsn(op, slot); }
    void ops(int... ops) { for (int op : ops) visitInsn(op); }
    void call(int op, String owner, String name, String desc) {
      visitMethodInsn(op, owner, name, desc, op == INVOKEINTERFACE);
    }
    void jump(int op, LabelNode label) { instructions.add(new JumpInsnNode(op, label)); }
    void mark(LabelNode label, int kind, Object... locals) {
      instructions.add(label);
      instructions.add(new FrameNode(kind, locals.length, locals, 0, null));
    }
    void nullExit(int op, Object... locals) {
      var next = new LabelNode();
      jump(op, next);
      ops(ACONST_NULL, ARETURN);
      mark(next, locals.length == 0 ? F_SAME : F_APPEND, locals);
    }
  }
}
