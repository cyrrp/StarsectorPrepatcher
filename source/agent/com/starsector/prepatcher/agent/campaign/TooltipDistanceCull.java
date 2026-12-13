package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.List;
import java.util.Map;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Both winner paths require distance < 150f * viewMult * scale. Test it after player exclusion. */
public final class TooltipDistanceCull implements StructuredPatch<TooltipDistanceCull.Plan> {
  private static final String FS = "com/fs/starfarer/";
  private static final String CAMPAIGN = FS + "campaign/";
  public static final String TARGET = CAMPAIGN + "F";
  private static final String ENTITY = CAMPAIGN + "CampaignEntity";
  private static final String ENGINE = CAMPAIGN + "CampaignEngine";
  private static final String LOCATION = CAMPAIGN + "BaseLocation";
  private static final String REPO = "com/fs/util/container/repo/ObjectRepository";
  private static final String VECTOR = "org/lwjgl/util/vector/Vector2f";
  private static final String LIST = "java/util/List";
  private static final String ITER = "java/util/Iterator";

  private static final String RADAR = FS + "api/StarsectorPrepatcherCursorRadar";
  private static final String PICK = "(Ljava/util/List;L" + LOCATION + ";L" + VECTOR + ";F)Ljava/util/List;";
  private final boolean candidates;

  public TooltipDistanceCull() { this(false); }

  public TooltipDistanceCull(boolean candidates) {
    this.candidates = candidates;
  }

  record Plan(InsnList code, MethodInsnNode list, AbstractInsnNode filters, AbstractInsnNode scale, AbstractInsnNode geometry,
      AbstractInsnNode cap, LabelNode test, FrameNode afterVisible, FrameNode secondBranch) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    require(TARGET.equals(node.name), "owner");
    // The second argument has different names on Windows, Linux and in the canonical namespace.
    var m = only(node.methods.stream().filter(method -> method.name.equals("o00000")
        && method.access == ACC_PUBLIC && method.desc.matches("\\(FL[^;]+;\\)V")).toList(), "tooltip update");
    String input = Type.getArgumentTypes(m.desc)[1].getInternalName();
    var iterator = only(calls(m, -1, null, "iterator", null).stream()
        .filter(c -> previousMeaningful(c) instanceof VarInsnNode v && v.getOpcode() == ALOAD && v.var == 2)
        .toList(), "tooltip input iterator");
    requireCall(iterator, INVOKEVIRTUAL, input, "iterator", "()Ljava/util/Iterator;", "tooltip input");
    require(!iterator.itf && m.tryCatchBlocks.isEmpty() && (m.localVariables == null || m.localVariables.isEmpty())
        && m.visibleLocalVariableAnnotations == null && m.invisibleLocalVariableAnnotations == null,
        "input dispatch, handlers or local metadata");
    return new Scan().match(m, input);
  }

  @Override
  public PatchReport mutate(Plan p) {
    var early = new InsnList();
    for (var n = p.scale; n != p.geometry; ) {
      var next = n.getNext();
      p.code.remove(n);
      early.add(n);
      n = next;
    }
    // Copy the second bound through its rejection edge. Keep both original comparisons intact.
    var labels = Map.of(p.test, p.test);
    for (var n = p.cap; ; n = n.getNext()) {
      if (n.getOpcode() >= 0) early.add(n.clone(labels));
      if (n instanceof JumpInsnNode) break;
    }
    p.code.insertBefore(p.filters, early);
    // Scale's APPEND moved with its join. Distance now becomes live at the first filter
    // continuation and stays live through the second branch via SAME frames.
    p.code.set(p.afterVisible, new FrameNode(F_APPEND, 1, new Object[]{FLOAT}, 0, null));
    p.code.set(p.secondBranch, new FrameNode(F_SAME, 0, null, 0, null));
    var report = new PatchReport();
    report.add("tooltip distance cull", 1);
    if (candidates) {
      var pick = new InsnList();
      pick.add(new VarInsnNode(ALOAD, 3));
      pick.add(new VarInsnNode(ALOAD, 4));
      pick.add(new VarInsnNode(FLOAD, 6));
      pick.add(new MethodInsnNode(INVOKESTATIC, RADAR, "pick", PICK, false));
      p.code.insert(p.list, pick);
      report.add("hyperspaceCursorRadar pick", 1);
    }
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    require(match(node).alreadyApplied, "missing early distance test");
  }

  private static void require(boolean ok, String detail) {
    if (!ok) throw mismatch("tooltip distance: " + detail);
  }

  private final class Scan {
    private AbstractInsnNode next;
    private LabelNode test;

    Match<Plan> match(MethodNode m, String input) {
      var list = only(calls(m, -1, null, "getList", null), "tooltip entity list");
      var start = previousMeaningful(previousMeaningful(list));
      next = start;
      call(INVOKEVIRTUAL, LOCATION, "getObjects", "()L" + REPO + ";");
      constant(Type.getObjectType(ENTITY));
      call(INVOKEVIRTUAL, REPO, "getList", "(Ljava/lang/Class;)Ljava/util/List;");
      boolean filtered = next instanceof VarInsnNode load && load.getOpcode() == ALOAD;
      if (filtered) {
        var(ALOAD, 3); var(ALOAD, 4); var(FLOAD, 6);
        call(INVOKESTATIC, RADAR, "pick", PICK);
      }
      requireCount("cursor candidates", countCalls(m, -1, RADAR, null, null), filtered ? 1 : 0);
      var(ASTORE, 7);
      constant(Float.MAX_VALUE); var(FSTORE, 8);
      constant(Float.MAX_VALUE); var(FSTORE, 9);
      op(ACONST_NULL); var(ASTORE, 10);
      var(ALOAD, 7); call(INVOKEINTERFACE, LIST, "iterator", "()Ljava/util/Iterator;");
      var(ASTORE, 12);
      test = jump(GOTO);
      var body = loopFrame(input, TOP);
      var(ALOAD, 12); call(INVOKEINTERFACE, ITER, "next", "()Ljava/lang/Object;");
      type(CHECKCAST, ENTITY); var(ASTORE, 11);
      var(ALOAD, 11);
      call(INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";");
      call(INVOKEVIRTUAL, ENGINE, "getPlayerFleet", "()L" + CAMPAIGN + "fleet/CampaignFleet;");
      filter(IF_ACMPNE);
      loopFrame(input, ENTITY);

      boolean patched = next != null && next.getOpcode() == FCONST_1;
      require(filtered == (patched && candidates), "partial cursor candidate group");
      if (patched) {
        distance();
        cap(test);
      }
      var filters = next;
      entity("isVisibleToPlayerFleet", "()Z"); filter(IFNE);
      var afterVisible = patched ? frame(F_APPEND, FLOAT) : frame(F_SAME);
      entity("isHidden", "()Z"); filter(IFEQ);
      frame(F_SAME);
      for (String tag : List.of("debris", "no_entity_tooltip")) {
        var(ALOAD, 11); constant(tag);
        call(INVOKEINTERFACE, ENTITY, "hasTag", "(Ljava/lang/String;)Z");
        filter(IFEQ);
        frame(F_SAME);
      }
      var scale = next;
      if (!patched) distance();

      var geometry = next;
      var(FLOAD, 14); var(FLOAD, 8); op(FCMPG);
      var second = jump(IFGE);
      withinRadius(second);
      cap(second);
      select();
      at(second);
      var secondBranch = patched ? frame(F_SAME) : frame(F_APPEND, FLOAT);
      var(FLOAD, 14); entity("getRadius", "()F"); op(FADD);
      var(FLOAD, 8); var(FLOAD, 9); op(FADD); var(FLOAD, 13); op(FMUL);
      less(test);
      withinRadius(test);
      var cap = next;
      cap(test);
      select();
      entity("getRadius", "()F"); var(FSTORE, 9);

      at(test);
      loopFrame(input, TOP);
      var(ALOAD, 12); call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
      require(nextMeaningful(jump(IFNE)) == nextMeaningful(body), "loop back edge");
      var(ALOAD, 10);
      var end = op(IFNONNULL);
      require(!hasExternalControlFlowEntry(m, start, previousMeaningful(end)), "external entry into scan");
      for (var n = end.getNext(); n != null; n = n.getNext()) {
        if (n instanceof VarInsnNode v) require(v.var != 8 && v.var != 9, "live search state");
      }
      return patched ? Match.alreadyApplied("tooltip distance and both winner branches verified")
          : Match.plan(new Plan(m.instructions, list, filters, scale, geometry, cap, test, afterVisible, secondBranch));
    }

    private void distance() {
      op(FCONST_1); var(FSTORE, 13);
      var(ALOAD, 11); type(INSTANCEOF, FS + "api/campaign/JumpPointAPI");
      var join = jump(IFEQ);
      constant(.67f); var(FSTORE, 13);
      at(join);
      frame(F_APPEND, FLOAT);
      var(ALOAD, 4); entity("getLocation", "()L" + VECTOR + ";");
      call(INVOKESTATIC, FS + "prototype/Utils", "return", "(L" + VECTOR + ";L" + VECTOR + ";)F");
      var(FSTORE, 14);
    }

    private void filter(int opcode) {
      var pass = jump(opcode);
      require(jump(GOTO) == test, "filter rejection");
      at(pass);
    }

    private void less(LabelNode fail) {
      op(FCMPG);
      require(jump(IFGE) == fail, "strict comparison edge");
    }

    private void withinRadius(LabelNode fail) {
      var(FLOAD, 14); entity("getRadius", "()F"); var(FLOAD, 13); op(FMUL);
      less(fail);
    }

    private void cap(LabelNode fail) {
      var(FLOAD, 14); constant(150f); var(FLOAD, 6); op(FMUL); var(FLOAD, 13); op(FMUL);
      less(fail);
    }

    private void select() {
      var(FLOAD, 14); var(FSTORE, 8); var(ALOAD, 11); var(ASTORE, 10);
    }

    private void entity(String name, String desc) {
      var(ALOAD, 11);
      call(INVOKEINTERFACE, ENTITY, name, desc);
    }

    private FrameNode loopFrame(String input, Object current) {
      return frame(F_FULL, TARGET, FLOAT, input, LOCATION, VECTOR, FS + "combat/CombatViewport",
          FLOAT, LIST, FLOAT, FLOAT, ENTITY, current, ITER);
    }

    private FrameNode frame(int kind, Object... locals) {
      require(next instanceof FrameNode f && f.type == kind && (f.stack == null || f.stack.isEmpty())
          && (f.local == null ? locals.length == 0 : f.local.equals(List.of(locals))), "scan stack map");
      return (FrameNode) op(-1);
    }

    private void at(LabelNode target) {
      require(next instanceof FrameNode && nextMeaningful(target) == nextMeaningful(next), "branch destination");
    }

    private LabelNode jump(int opcode) {
      return ((JumpInsnNode) op(opcode)).label;
    }

    private void var(int opcode, int slot) {
      requireVar(op(opcode), opcode, slot, "tooltip local " + slot);
    }

    private void constant(Object value) {
      require(value.equals(((LdcInsnNode) op(LDC)).cst), "constant " + value);
    }

    private void type(int opcode, String value) {
      require(value.equals(((TypeInsnNode) op(opcode)).desc), "type " + value);
    }

    private void call(int opcode, String owner, String name, String desc) {
      var c = (MethodInsnNode) op(opcode);
      requireCall(c, opcode, owner, name, desc, "tooltip " + name);
      require(c.itf == (opcode == INVOKEINTERFACE), "dispatch " + name);
    }

    private AbstractInsnNode op(int opcode) {
      var n = next;
      require(n != null && n.getOpcode() == opcode, "expected opcode " + opcode);
      next = n.getNext();
      while (next instanceof LabelNode || next instanceof LineNumberNode) next = next.getNext();
      return n;
    }
  }
}
