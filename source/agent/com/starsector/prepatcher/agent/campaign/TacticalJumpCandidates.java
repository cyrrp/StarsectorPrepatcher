package com.starsector.prepatcher.agent.campaign;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.JUMP_DESTINATION;
import static com.starsector.prepatcher.agent.PrepatcherTransformer.JUMP_POINT;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.removeInstructionRange;
import static com.starsector.prepatcher.agent.bytecode.Names.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Check the two point flags once, on the first live destination accepted by either identity test. */
public final class TacticalJumpCandidates implements StructuredPatch<TacticalJumpCandidates.Plan> {
  public static final String TARGET = "com/fs/starfarer/campaign/ai/TacticalModule";
  private static final String PLAN = "com/fs/starfarer/campaign/ai/CampaignFleetAI$JumpPlan";
  private static final String DESC = "(" + LOCATION_DESC + ")L" + PLAN + ";";
  private static final String MEMORY = "com/fs/starfarer/api/campaign/rules/MemoryAPI";
  private static final String FLEET = "com/fs/starfarer/campaign/fleet/CampaignFleet";
  private static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String SITE = "tactical jump candidate loop";

  record Plan(MethodNode method, AbstractInsnNode flags, AbstractInsnNode destinations, AbstractInsnNode distance,
      LabelNode outer, List<FrameNode> frames) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!TARGET.equals(node.name)) throw mismatch("expected TacticalModule");
    MethodNode m = requireMethod(node, "computeJumpPlanTo", DESC);
    if ((m.access & ACC_STATIC) != 0 || !m.tryCatchBlocks.isEmpty()) throw mismatch(SITE + " context changed");
    requireCount(SITE + " memory reads", countCalls(m, -1, JUMP_POINT, "getMemoryWithoutUpdate", null), 2);
    var anchor = only(calls(m, INVOKEVIRTUAL, JUMP_POINT, "isStarAnchor", "()Z"), SITE);
    var load = requireVar(previousMeaningful(anchor), ALOAD, SITE);
    var store = requireVar(previousMeaningful(load), ASTORE, SITE);
    if (load.var != store.var || !(previousMeaningful(store) instanceof TypeInsnNode cast)
        || cast.getOpcode() != CHECKCAST || !JUMP_POINT.equals(cast.desc)) throw mismatch(SITE + " point changed");
    var next = asMethod(previousMeaningful(cast), SITE);
    requireCall(next, INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", SITE);
    var outerBody = requireVar(previousMeaningful(next), ALOAD, SITE);
    int point = load.var;
    var c = new Cursor(nextMeaningful(anchor));
    var enter = c.branch(IFEQ);
    var outer = c.branch(GOTO);
    c.at(enter);
    var flags = c.next;
    boolean patched = flags.getOpcode() == ICONST_0;
    int checked = m.maxLocals;
    if (patched) {
      c.take(ICONST_0);
      checked = c.slot(ISTORE);
      int uses = 0;
      for (var n : m.instructions) {
        if (n instanceof VarInsnNode v && v.var == checked || n instanceof IincInsnNode i && i.var == checked) uses++;
      }
      requireCount(SITE + " flag local uses", uses, 3);
    } else c.flags(point, outer, false);

    var destinations = c.next;
    c.local(ALOAD, point);
    c.call(INVOKEVIRTUAL, JUMP_POINT, "getDestinations", "()" + LIST_DESC);
    c.call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    int iterator = c.slot(ASTORE);
    var inner = c.branch(GOTO);
    var body = c.next;
    c.local(ALOAD, iterator);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;");
    if (!(c.take(CHECKCAST) instanceof TypeInsnNode type) || !JUMP_DESTINATION.equals(type.desc))
      throw mismatch(SITE + " destination cast changed");
    int dest = c.slot(ASTORE);
    c.destination(dest, false);
    c.edge(IFNULL, inner);
    c.destination(dest, true);
    c.local(ALOAD, 1);
    var accepted = c.branch(IF_ACMPEQ);
    c.slot(ILOAD);
    c.edge(IFEQ, inner);
    c.local(ALOAD, requireStoredCallResultLocal(m, INVOKEVIRTUAL, "com/fs/starfarer/campaign/CampaignEngine",
        "getHyperspace", "()Lcom/fs/starfarer/campaign/Hyperspace;", SITE));
    c.destination(dest, true);
    c.edge(IF_ACMPNE, inner);
    c.at(accepted);
    FrameNode skipFrame = null;
    if (patched) {
      c.local(ILOAD, checked);
      var skip = c.branch(IFNE);
      c.flags(point, outer, true);
      c.take(ICONST_1);
      c.local(ISTORE, checked);
      c.at(skip);
      skipFrame = frame(skip, F_SAME);
    }

    var distance = c.next;
    c.local(ALOAD, point);
    c.call(INVOKEVIRTUAL, JUMP_POINT, "getLocation", "()" + VECTOR);
    c.local(ALOAD, 0);
    c.field(GETFIELD, TARGET, "fleet", "L" + FLEET + ";");
    c.call(INVOKEVIRTUAL, FLEET, "getLocation", "()" + VECTOR);
    c.call(INVOKESTATIC, "com/fs/starfarer/prototype/Utils", "return", "(" + VECTOR + VECTOR + ")F");
    int value = c.slot(FSTORE);
    c.local(FLOAD, value);
    int best = c.slot(FLOAD);
    c.take(FCMPG);
    c.edge(IFGE, inner);
    c.local(FLOAD, value);
    c.local(FSTORE, best);
    c.local(ALOAD, point);
    var winner = requireVar(c.take(ASTORE), ASTORE, SITE);
    c.local(ALOAD, dest);
    var link = requireVar(c.take(ASTORE), ASTORE, SITE);
    c.edge(GOTO, outer);
    c.at(inner);
    c.local(ALOAD, iterator);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
    var repeat = c.branch(IFNE);
    c.at(outer);
    c.local(ALOAD, outerBody.var);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
    if (nextMeaningful(c.branch(IFNE)) != outerBody || nextMeaningful(repeat) != body
        || hasExternalControlFlowEntry(m, outerBody, previousMeaningful(outer)))
      throw mismatch(SITE + " unexpected entry");
    c.local(ALOAD, winner.var);
    c.branch(IFNONNULL);
    requirePlanArguments(m, winner, link);

    var frames = List.of(frame(repeat, F_FULL), frame(accepted, F_FULL), frame(inner, F_FULL));
    // Any other frame can drop the new local before the destination loop's back edge.
    for (var n = patched ? flags : destinations; n != outer; n = n.getNext()) {
      if (n == null || n instanceof FrameNode f && f != skipFrame && !frames.contains(f))
        throw mismatch(SITE + " unexpected frame in flag lifetime");
    }
    for (var f : frames)
      if (f.local.contains(LONG) || f.local.contains(DOUBLE) || (patched
          ? f.local.size() <= checked || !INTEGER.equals(f.local.get(checked)) : f.local.size() > checked))
        throw mismatch(SITE + " flag local changed");
    if (patched) return Match.alreadyApplied("verified per-point tactical flags at the accepted destination");
    return Match.plan(new Plan(m, flags, destinations, distance, outer, frames));
  }

  private static void requirePlanArguments(MethodNode m, VarInsnNode winner, VarInsnNode link) {
    var ctor = only(calls(m, INVOKESPECIAL, PLAN, "<init>", "(L" + JUMP_POINT + ";L" + JUMP_DESTINATION + ";)V"),
        SITE + " JumpPlan constructor");
    var frames = sourceFrames(TARGET, m);
    var stores = List.of(winner, link);
    for (int i = 0; i < stores.size(); i++) {
      var store = stores.get(i);
      var sources = frameBefore(m, ctor, frames).getLocal(store.var).insns;
      if (!sourceIsLocal(argumentSource(m, ctor, frames, i), ALOAD, store.var)
          || sources.size() != 2 || !sources.contains(store))
        throw mismatch(SITE + " JumpPlan argument " + i + " changed");
      for (var source : sources)
        if (source != store && !isNullStore(source)) throw mismatch(SITE + " unexpected winner assignment");
    }
  }

  private static boolean isNullStore(AbstractInsnNode source) {
    var value = previousMeaningful(source);
    return source.getOpcode() == ASTORE && value != null && value.getOpcode() == ACONST_NULL;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    MethodNode m = plan.method;
    int checked = m.maxLocals++;
    // A tie or NaN goes back to the destination iterator. Keep the successful checks across that edge.
    for (var frame : plan.frames) {
      frame.local = new ArrayList<>(frame.local);
      while (frame.local.size() < checked) frame.local.add(TOP);
      frame.local.add(INTEGER);
    }
    var skip = new LabelNode();
    var lazy = new InsnList();
    lazy.add(new VarInsnNode(ILOAD, checked));
    lazy.add(new JumpInsnNode(IFNE, skip));
    for (var x = plan.flags; x != plan.destinations; x = nextMeaningful(x)) {
      if (x.getOpcode() == IFEQ) lazy.add(new JumpInsnNode(IFNE, plan.outer));
      else if (x.getOpcode() != GOTO) lazy.add(x.clone(null));
    }
    lazy.add(new InsnNode(ICONST_1));
    lazy.add(new VarInsnNode(ISTORE, checked));
    lazy.add(skip);
    lazy.add(new FrameNode(F_SAME, 0, null, 0, null));
    m.instructions.insertBefore(plan.distance, lazy);
    m.instructions.insertBefore(plan.flags, new InsnNode(ICONST_0));
    m.instructions.insertBefore(plan.flags, new VarInsnNode(ISTORE, checked));
    removeInstructionRange(m, plan.flags, plan.destinations.getPrevious(), SITE);
    var report = new PatchReport();
    report.add("tactical jump flags moved to first matching destination", 2);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch(SITE + " missing lazy checks");
  }

  private static FrameNode frame(LabelNode label, int kind) {
    for (var n = label.getNext(); n != null && n.getOpcode() < 0; n = n.getNext())
      if (n instanceof FrameNode f && f.type == kind && (f.stack == null || f.stack.isEmpty())) return f;
    throw mismatch(SITE + " stack map changed");
  }

  private static final class Cursor {
    AbstractInsnNode next;
    Cursor(AbstractInsnNode next) { this.next = next; }
    AbstractInsnNode take(int op) {
      var n = next;
      if (n == null || n.getOpcode() != op) throw mismatch(SITE + " expected opcode " + op);
      next = nextMeaningful(n);
      return n;
    }
    int slot(int op) { return requireVar(take(op), op, SITE).var; }
    void local(int op, int slot) {
      if (slot(op) != slot) throw mismatch(SITE + " local changed");
    }
    LabelNode branch(int op) { return requireJump(take(op), op, SITE).label; }
    void edge(int op, LabelNode label) {
      if (branch(op) != label) throw mismatch(SITE + " branch target changed");
    }
    void at(LabelNode label) {
      if (next == null || nextMeaningful(label) != next) throw mismatch(SITE + " join changed");
    }
    void call(int op, String owner, String name, String desc) {
      var call = asMethod(take(op), SITE);
      requireCall(call, op, owner, name, desc, SITE);
      if (call.itf != (op == INVOKEINTERFACE)) throw mismatch(SITE + " call kind changed");
    }
    void field(int op, String owner, String name, String desc) {
      if (!(take(op) instanceof FieldInsnNode f) || !owner.equals(f.owner) || !name.equals(f.name)
          || !desc.equals(f.desc)) throw mismatch(SITE + " field changed");
    }
    void destination(int dest, boolean location) {
      local(ALOAD, dest);
      call(INVOKEVIRTUAL, JUMP_DESTINATION, "getDestination", "()" + ENTITY_TOKEN_DESC);
      if (location) call(INVOKEINTERFACE, "com/fs/starfarer/api/campaign/SectorEntityToken",
          "getContainingLocation", "()" + LOCATION_DESC);
    }
    void flags(int point, LabelNode outer, boolean patched) {
      for (int i = 0; i < 2; i++) {
        local(ALOAD, point);
        call(INVOKEVIRTUAL, JUMP_POINT, "getMemoryWithoutUpdate", "()L" + MEMORY + ";");
        if (i == 0) requireString(take(LDC), "$unstable", SITE);
        else field(GETSTATIC, "com/fs/starfarer/api/impl/campaign/shared/WormholeManager", "WORMHOLE",
            "Ljava/lang/String;");
        call(INVOKEINTERFACE, MEMORY, "getBoolean", "(Ljava/lang/String;)Z");
        if (patched) edge(IFNE, outer);
        else {
          var pass = branch(IFEQ);
          edge(GOTO, outer);
          at(pass);
        }
      }
    }
  }
}
