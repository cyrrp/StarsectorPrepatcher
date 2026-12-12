package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.loadOwnedTemplate;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.ArrayList;
import java.util.List;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceValue;

/** Keep both vanilla partitions and the subsequent floating-point accumulation in updateCounts. */
public final class FleetSensorSelection implements StructuredPatch<FleetSensorSelection.Plan> {
  private static final String FLEET = "com/fs/starfarer/campaign/fleet/CampaignFleet";
  private static final String UTILS = "com/fs/starfarer/prototype/Utils";
  private static final String RANK = "smo$sensorRank";
  private static final String DESC = "([FI)I";
  private static final String LABEL = "fleet sensor selection";

  record Plan(ClassNode fleet, MethodNode counts, List<Site> sites, MethodNode helper) {}
  private record Site(AbstractInsnNode load, MethodInsnNode select, AbstractInsnNode array,
      AbstractInsnNode length, AbstractInsnNode limit) {}

  // Copied into CampaignFleet. With identical bits every swap is unobservable and the first
  // partition puts the boundary at zero. Rank zero therefore terminates after that partition.
  private static int smo$sensorRank(float[] values, int rank) {
    if (rank <= 0 || values == null || rank >= values.length || Float.isNaN(values[0])) return rank;
    // Keep vanilla's signed (left + right) / 2 pivot overflow behavior on very large arrays.
    if (rank > Integer.MAX_VALUE - (values.length - 1)) return rank;
    int bits = Float.floatToRawIntBits(values[0]);
    for (int i = 1; i < values.length; i++) {
      if (Float.floatToRawIntBits(values[i]) != bits) return rank;
    }
    return 0;
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!FLEET.equals(node.name)) throw mismatch("expected CampaignFleet");
    MethodNode counts = requireMethod(node, "updateCounts", "()V");
    if ((counts.access & ACC_STATIC) != 0) throw mismatch("static updateCounts");
    var sites = calls(counts, -1, UTILS, null, "([FI)F");
    requireCount(LABEL, sites.size(), 2);
    if (!sites.get(0).name.equals(sites.get(1).name)) throw mismatch("different fleet sensor selectors");
    MethodNode helper = optionalMethod(node, RANK, DESC);
    boolean patched = helper != null;
    if (node.methods.stream().anyMatch(m -> m.name.equals(RANK) && m != helper))
      throw mismatch("conflicting fleet sensor rank method");
    requireCount(RANK, countCallsInClass(node, FLEET, RANK, null), patched ? 2 : 0);
    String owner = FleetSensorSelection.class.getName().replace('.', '/');
    MethodNode expected = requireMethod(loadOwnedTemplate(owner, "/" + owner + ".class", LABEL), RANK, DESC);
    expected.access |= ACC_SYNTHETIC;
    if (patched && (helper.access != expected.access || !helper.tryCatchBlocks.isEmpty()
        || !body(helper).equals(body(expected)))) throw mismatch("changed fleet sensor rank helper");

    var frames = sourceFrames(node.name, counts);
    var profile = site(counts, frames, sites.get(0), patched);
    var strength = site(counts, frames, sites.get(1), patched);
    if (profile.array == strength.array || profile.length != profile.array || strength.length != profile.array
        || profile.limit != strength.limit) throw mismatch("changed sensor arrays or shared limit");
    if (patched) return Match.alreadyApplied("both fleet sensor ranks and helper verified");
    return Match.plan(new Plan(node, counts, List.of(profile, strength), expected));
  }

  private static Site site(MethodNode method, Frame<SourceValue>[] frames, MethodInsnNode select, boolean patched) {
    if (select.getOpcode() != INVOKESTATIC || select.itf) throw mismatch("expected static Utils selector");
    var frame = frameBefore(method, select, frames);
    var input = argumentSource(method, select, frames, 0);
    AbstractInsnNode sub = previousMeaningful(select);
    if (patched) {
      var rank = requireSourceMethod(argumentSource(method, select, frames, 1), INVOKESTATIC, FLEET, RANK, DESC, LABEL);
      if (sub != rank || rank.itf) throw mismatch("changed sensor rank call");
      sub = previousMeaningful(rank);
    }
    if (sub == null || sub.getOpcode() != ISUB) throw mismatch("expected sensor rank subtraction");
    var limit = requireVar(previousMeaningful(sub), ILOAD, LABEL);
    var size = previousMeaningful(limit);
    if (size == null || size.getOpcode() != ARRAYLENGTH) throw mismatch("expected sensor array length");
    var length = requireVar(previousMeaningful(size), ALOAD, LABEL);
    var start = previousMeaningful(length);
    if (patched) {
      if (!sourceIsOpcode(input, DUP) || !sourceContains(input, start)) throw mismatch("missing sensor array duplicate");
      input = stackTop(frameBefore(method, start, frames));
      start = previousMeaningful(start);
    }
    int array = requireLoadedLocal(input, ALOAD, LABEL);
    requireVar(start, ALOAD, array, LABEL);
    requireVar(nextMeaningful(select), FSTORE, LABEL);
    if (hasExternalControlFlowEntry(method, start, nextMeaningful(select))) throw mismatch("split sensor selection");
    // DUP keeps an extra array reference live until the rank call. COMPUTE_MAXS retains stack maps.
    for (var insn = start.getNext(); insn != select; insn = insn.getNext()) {
      if (insn instanceof FrameNode) throw mismatch("intermediate stack map in fleet sensor selection");
    }
    var store = soleSource(frame.getLocal(array));
    if (!(soleSource(stackTop(frameBefore(method, store, frames))) instanceof IntInsnNode allocation)
        || allocation.getOpcode() != NEWARRAY || allocation.operand != T_FLOAT) throw mismatch("expected float array");
    var cap = requireVar(soleSource(frame.getLocal(limit.var)), ISTORE, LABEL);
    requireSourceMethod(stackTop(frameBefore(method, cap, frames)), INVOKESTATIC, "java/lang/Math", "min", "(II)I", LABEL);
    return new Site(start, select, store, soleSource(frame.getLocal(length.var)), cap);
  }

  private static AbstractInsnNode soleSource(SourceValue value) {
    return onlyInsn(List.copyOf(value.insns), LABEL);
  }

  private static SourceValue stackTop(Frame<SourceValue> frame) {
    if (frame.getStackSize() == 0) throw mismatch("missing sensor input");
    return frame.getStack(frame.getStackSize() - 1);
  }

  // Match every executable operand, including the destination of each branch, across serialization.
  private static List<Object> body(MethodNode method) {
    var code = meaningfulInstructions(method);
    List<Object> result = new ArrayList<>();
    for (var insn : code) {
      result.add(insn.getOpcode());
      if (insn instanceof VarInsnNode v) result.add(v.var);
      else if (insn instanceof IincInsnNode i) result.add(List.of(i.var, i.incr));
      else if (insn instanceof MethodInsnNode m) result.add(List.of(m.owner, m.name, m.desc, m.itf));
      else if (insn instanceof JumpInsnNode j) result.add(code.indexOf(nextMeaningful(j.label)));
      else if (insn instanceof LdcInsnNode c) result.add(c.cst);
      else if (!(insn instanceof InsnNode)) throw mismatch("unexpected sensor rank instruction");
    }
    return result;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    plan.fleet.methods.add(plan.helper);
    for (var site : plan.sites) {
      plan.counts.instructions.insert(site.load, new InsnNode(DUP));
      plan.counts.instructions.insertBefore(site.select, new MethodInsnNode(INVOKESTATIC, FLEET, RANK, DESC, false));
    }
    plan.counts.maxStack++;
    PatchReport report = new PatchReport();
    report.add("uniform fleet sensor ranks", plan.sites.size());
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch("missing fleet sensor rank adjustment");
  }
}
