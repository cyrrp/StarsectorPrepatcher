package com.starsector.prepatcher.agent.campaign;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Only short-circuit the callback-free path from the inner engagement check to its continue. */
public final class FleetEncounterGeometry implements StructuredPatch<FleetEncounterGeometry.Plan> {
  private static final String SITE = "BaseLocation.advance fleet encounter";
  private static final String FLEET = "com/fs/starfarer/campaign/fleet/CampaignFleet";
  private static final String ENGINE = "com/fs/starfarer/campaign/CampaignEngine";
  private static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String BATTLE = "()Lcom/fs/starfarer/api/campaign/BattleAPI;";
  private static final String TARGET = "()Lcom/fs/starfarer/api/campaign/SectorEntityToken;";

  record Plan(MethodNode method, AbstractInsnNode geometry, InsnList guard) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!node.name.equals("com/fs/starfarer/campaign/BaseLocation")) return Match.incompatible(SITE);
    MethodNode method = requireMethod(node, "advance", "(FLcom/fs/starfarer/util/oOOO/new;)V");
    only(calls(method, INVOKEVIRTUAL, ENGINE, "isInFastAdvance", "()Z"), SITE);
    var checks = calls(method, INVOKEVIRTUAL, FLEET, "canBeEngaged", "()Z");
    requireCountAtLeast(SITE, checks.size(), 2);
    int left = requireVar(previousMeaningful(checks.get(0)), ALOAD, SITE).var;
    int right = requireVar(previousMeaningful(checks.get(1)), ALOAD, SITE).var;
    if (left == right) throw mismatch(SITE + " aliased pair");

    Cursor c = new Cursor(previousMeaningful(checks.get(0)));
    c.get(left, "canBeEngaged", "()Z");
    var enabled = c.branch(IFNE);
    c.take(GOTO);
    c.at(enabled);
    c.take(ILOAD);
    c.take(ICONST_1);
    c.take(IADD);
    int index = c.local(ISTORE);
    c.take(GOTO);
    c.take(ALOAD);
    c.var(ILOAD, index);
    c.call(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;");
    if (!FLEET.equals(((TypeInsnNode) c.take(CHECKCAST)).desc)) throw mismatch(SITE + " inner fleet");
    c.var(ASTORE, right);
    c.get(right, "canBeEngaged", "()Z");
    var eligible = c.branch(IFNE);
    var skip = c.branch(GOTO);
    if (!(nextMeaningful(skip) instanceof IincInsnNode step) || step.var != index || step.incr != 1)
      throw mismatch(SITE + " inner continue");
    c.at(eligible);

    LabelNode geometry = new LabelNode();
    InsnList guard = guard(left, right, geometry, skip);
    boolean patched = nextMeaningful(c.current) instanceof MethodInsnNode m && m.name.equals("getClass");
    if (patched) c.guard(guard, geometry, step);
    var distance = c.current;
    c.get(left, "getLocation", "()" + VECTOR);
    c.get(right, "getLocation", "()" + VECTOR);
    c.call(INVOKESTATIC, "com/fs/starfarer/prototype/Utils", "return", "(" + VECTOR + VECTOR + ")F");
    int separation = c.local(FSTORE);
    c.get(left, "getSelectionSize", "()F");
    c.get(right, "getSelectionSize", "()F");
    c.take(FADD);
    int radius = c.local(FSTORE);
    if (radius == separation) throw mismatch(SITE + " aliased floats");
    c.call(INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";");
    c.call(INVOKEVIRTUAL, ENGINE, "isInFastAdvance", "()Z");
    var normal = c.branch(IFEQ);
    c.var(FLOAD, radius);
    if (!isFloat((LdcInsnNode) c.take(LDC), 1000f)) throw mismatch(SITE + " fast range");
    c.take(FADD);
    c.var(FSTORE, radius);
    c.at(normal);
    for (int fleet : new int[]{left, right}) {
      c.get(fleet, "getBattle", BATTLE);
      var absent = c.branch(IFNULL);
      c.take(ICONST_1);
      var done = c.branch(GOTO);
      c.at(absent);
      c.take(ICONST_0);
      c.at(done);
    }
    c.take(IXOR);
    var targets = c.branch(IFEQ);
    if (hasExternalControlFlowEntry(method, nextMeaningful(eligible), previousMeaningful(c.current)))
      throw mismatch(SITE + " external entry");

    // Both battles are null on the new edge. Prove the existing no-support edge reaches
    // both short-circuit identity tests, with the same continue as a failed engagement.
    c = new Cursor(nextMeaningful(targets));
    c.get(left, "getInteractionTarget", TARGET);
    c.var(ALOAD, right);
    var interacting = c.branch(IF_ACMPEQ);
    c.get(right, "getInteractionTarget", TARGET);
    c.var(ALOAD, left);
    if (nextMeaningful(c.branch(IF_ACMPNE)) != step) throw mismatch(SITE + " unrelated pair continue");
    c.at(interacting);
    if (patched) return Match.alreadyApplied(SITE + " geometry guarded");
    guard.add(geometry);
    guard.add(new FrameNode(F_SAME, 0, null, 0, null));
    return Match.plan(new Plan(method, distance, guard));
  }

  // The original virtual calls must still run in order for overrides. For direct dispatch the
  // battle and target reads are plain fields. Never move geometry across a station/battle callback.
  private static InsnList guard(int left, int right, LabelNode geometry, LabelNode skip) {
    InsnList out = new InsnList();
    for (int fleet : new int[]{left, right}) {
      out.add(new VarInsnNode(ALOAD, fleet));
      direct(out, FLEET, geometry);
      out.add(new VarInsnNode(ALOAD, fleet));
      out.add(new MethodInsnNode(INVOKEVIRTUAL, FLEET, "getBattle", BATTLE));
      out.add(new JumpInsnNode(IFNONNULL, geometry));
      out.add(new VarInsnNode(ALOAD, fleet));
      out.add(new MethodInsnNode(INVOKEVIRTUAL, FLEET, "getLocation", "()" + VECTOR));
      out.add(new JumpInsnNode(IFNULL, geometry));
    }
    out.add(new MethodInsnNode(INVOKESTATIC, ENGINE, "getInstance", "()L" + ENGINE + ";"));
    direct(out, ENGINE, geometry);
    for (int fleet : new int[]{left, right}) {
      out.add(new VarInsnNode(ALOAD, fleet));
      out.add(new MethodInsnNode(INVOKEVIRTUAL, FLEET, "getInteractionTarget", TARGET));
      out.add(new VarInsnNode(ALOAD, fleet == left ? right : left));
      out.add(new JumpInsnNode(fleet == left ? IF_ACMPEQ : IF_ACMPNE, fleet == left ? geometry : skip));
    }
    return out;
  }

  private static void direct(InsnList out, String owner, LabelNode geometry) {
    out.add(new MethodInsnNode(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;"));
    out.add(new LdcInsnNode(Type.getObjectType(owner)));
    out.add(new JumpInsnNode(IF_ACMPNE, geometry));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.method.instructions.insertBefore(plan.geometry, plan.guard);
    PatchReport report = new PatchReport();
    report.add(SITE + " unrelated pair guard", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch(SITE + " guard missing");
  }

  private static final class Cursor {
    AbstractInsnNode current;
    Cursor(AbstractInsnNode first) { current = first; }
    AbstractInsnNode take(int opcode) {
      var n = current;
      if (n == null || n.getOpcode() != opcode) throw mismatch(SITE + " expected opcode " + opcode);
      current = nextMeaningful(n);
      return n;
    }
    int local(int opcode) { return ((VarInsnNode) take(opcode)).var; }
    LabelNode branch(int opcode) { return ((JumpInsnNode) take(opcode)).label; }
    void at(LabelNode label) {
      if (current != nextMeaningful(label)) throw mismatch(SITE + " branch changed");
    }
    void var(int opcode, int slot) { requireVar(take(opcode), opcode, slot, SITE); }
    void call(int opcode, String owner, String name, String desc) {
      var m = asMethod(take(opcode), SITE);
      requireCall(m, opcode, owner, name, desc, SITE);
      if (m.itf != (opcode == INVOKEINTERFACE)) throw mismatch(SITE + " call kind changed");
    }
    void guard(InsnList expected, LabelNode geometry, IincInsnNode step) {
      LabelNode entry = null;
      for (AbstractInsnNode n : expected) {
        if (n instanceof VarInsnNode v) var(ALOAD, v.var);
        else if (n instanceof MethodInsnNode m) call(m.getOpcode(), m.owner, m.name, m.desc);
        else if (n instanceof LdcInsnNode l) {
          if (!l.cst.equals(((LdcInsnNode) take(LDC)).cst)) throw mismatch(SITE + " receiver");
        } else {
          var target = branch(n.getOpcode());
          if (entry == null) entry = target;
          if (nextMeaningful(target) != (((JumpInsnNode) n).label == geometry ? nextMeaningful(entry) : step))
            throw mismatch(SITE + " altered guard");
        }
      }
      at(entry);
      if (current == null || !(current.getPrevious() instanceof FrameNode frame) || frame.type != F_SAME)
        throw mismatch(SITE + " geometry frame");
    }
    void get(int fleet, String name, String desc) {
      var(ALOAD, fleet);
      call(INVOKEVIRTUAL, FLEET, name, desc);
    }
  }
}
