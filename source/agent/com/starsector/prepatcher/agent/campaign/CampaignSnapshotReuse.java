package com.starsector.prepatcher.agent.campaign;

import static com.starsector.prepatcher.agent.bytecode.Allocations.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Names.HOOKS;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.PrepatcherLog;
import com.starsector.prepatcher.agent.bytecode.AllocationSpec;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.PatchState;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Both passes must agree on their entity source. The token and script snapshots stay complete. */
public final class CampaignSnapshotReuse implements StructuredPatch<CampaignSnapshotReuse.Plan> {
  private static final String DESC = "(FLcom/fs/starfarer/util/oOOO/new;)V";
  private static final String FILTER = "(Ljava/util/List;Lcom/fs/starfarer/campaign/BaseLocation;FZ)Ljava/util/Collection;";
  private final boolean groups;

  public CampaignSnapshotReuse() { this(false); }

  public CampaignSnapshotReuse(boolean groups) {
    this.groups = groups;
  }

  record Plan(String owner, Pass main, Pass paused, boolean filter) {}
  record Pass(MethodNode method, AllocationSpec snapshots, boolean installScope, boolean patched,
      MethodInsnNode copy, boolean entities, boolean filtered) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    var main = pass(node, "advance", "borrowLocationAdvanceSnapshot", 3, ICONST_0);
    var paused = pass(node, "advanceEvenIfPaused", "borrowPausedLocationSnapshot", 2, ICONST_1);
    boolean filter = groups && main.entities && paused.entities;
    if (main.patched != paused.patched || main.filtered != paused.filtered
        || main.filtered != (main.patched && filter)) return Match.incompatible("partial location snapshot group");
    if (main.patched) return Match.alreadyApplied("both location snapshot scopes, entity sources and uses verified");
    if (groups && !filter) PrepatcherLog.warn("hyperspacePointGroups omitted: location entity source changed");
    return Match.plan(new Plan(node.name, main, paused, filter));
  }

  private static Pass pass(ClassNode node, String name, String hook, int count, int flag) {
    var spec = new AllocationSpec("java/util/ArrayList", "(Ljava/util/Collection;)V", hook,
        "(Ljava/util/Collection;)Ljava/util/List;", count);
    MethodNode method = requireMethod(node, name, DESC);
    boolean installScope = scratchScopeState(node.name, method, name) == PatchState.ORIGINAL;
    boolean patched = snapshotAllocationGroupState(node.name, method, spec, installScope, name) == PatchState.PATCHED;
    var copy = patched ? calls(method, INVOKESTATIC, HOOKS, hook, spec.hookDesc()).get(0)
        : calls(method, INVOKESPECIAL, spec.type(), "<init>", spec.constructorDesc()).get(0);
    var source = previousMeaningful(copy);
    boolean filtered = countCalls(method, -1, PointGroupWakeups.RUNTIME, null, null) != 0;
    if (filtered) {
      requireCount(name, countCalls(method, -1, PointGroupWakeups.RUNTIME, null, null), 1);
      requireCall(asMethod(source, name), INVOKESTATIC, PointGroupWakeups.RUNTIME, "filter", FILTER, name);
      source = previousMeaningful(source);
      if (source == null || source.getOpcode() != flag) throw mismatch(name + " wrong entity pass");
      requireVar(source = previousMeaningful(source), FLOAD, 1, name);
      requireVar(source = previousMeaningful(source), ALOAD, 0, name);
      source = previousMeaningful(source);
    }
    boolean entities = source instanceof MethodInsnNode call && callMatches(call, INVOKEVIRTUAL,
        "com/fs/util/container/repo/ObjectRepository", "getList", "(Ljava/lang/Class;)Ljava/util/List;")
        && previousMeaningful(source) instanceof LdcInsnNode type
        && Type.getObjectType("com/fs/starfarer/campaign/CampaignEntity").equals(type.cst);
    return new Pass(method, spec, installScope, patched, copy, entities, filtered);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var report = new PatchReport();
    install(plan, plan.main, ICONST_0, report);
    install(plan, plan.paused, ICONST_1, report);
    return report;
  }

  private static void install(Plan plan, Pass pass, int flag, PatchReport report) {
    var method = pass.method;
    if (pass.installScope) installScratchScope(plan.owner, method, method.name);
    report.add(method.name + " snapshots", replaceSnapshotAllocationGroup(plan.owner, method,
        pass.snapshots, pass.installScope, method.name));
    if (plan.filter) {
      var filter = new InsnList();
      filter.add(new VarInsnNode(ALOAD, 0));
      filter.add(new VarInsnNode(FLOAD, 1));
      filter.add(new InsnNode(flag));
      filter.add(new MethodInsnNode(INVOKESTATIC, PointGroupWakeups.RUNTIME, "filter", FILTER, false));
      method.instructions.insertBefore(pass.copy, filter);
      report.add("hyperspacePointGroups " + method.name, 1);
    }
  }
}
