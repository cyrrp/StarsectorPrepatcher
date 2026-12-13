package com.starsector.prepatcher.agent.economy;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import java.util.List;

import static com.starsector.prepatcher.agent.patch.PatchAction.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.PrepatcherTransformer.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.PatchAction;
import com.starsector.prepatcher.agent.patch.AlreadyPatchedException;
import com.starsector.prepatcher.agent.patch.ComponentSelection;

/**
 * Owns Market.advance(F)V. Iteration consumes the persistent snapshots in the
 * final semantic body. All selected edits share one commit and postcondition.
 */
public final class MarketAdvancePlan implements StructuredPatch<MarketAdvancePlan.Plan> {
  private static final String MASK_FIELD = "smo$marketAdvancePlanMask";

  private final int requestedMask;
  private final PatchAction persistentSnapshots;
  private final PatchAction commodityTemporal;
  private final PatchAction entryObservation;
  private final PatchAction schedulerBoundary;

  public MarketAdvancePlan(int requestedMask, int marketStructureAuditFrames, PatchAction entryObservation) {
    this.requestedMask = requestedMask;
    this.persistentSnapshots = structured(new MarketPersistentSnapshots(marketStructureAuditFrames));
    this.commodityTemporal = structured(new MarketCommodityTemporalFastPath());
    this.entryObservation = entryObservation;
    this.schedulerBoundary = structured(new MarketSchedulerSemanticBoundary());
  }

  record Plan(ClassNode node, int featureMask, byte[] plannedBytes, PatchReport report) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (requestedMask == 0) { return Match.incompatible("Market.advance patch plan has an empty feature mask"); }
    if ((requestedMask & MARKET_ADVANCE_FEATURE_ITERATION) != 0
        && (requestedMask & MARKET_ADVANCE_FEATURE_PERSISTENT_SNAPSHOTS) == 0) {
      return Match.incompatible("Market iteration requires persistent snapshots");
    }
    rejectLegacyMarketAdvanceMarkers(node);

    boolean owned = hasPatchMarker(node, MARKET_ADVANCE_PLAN_PATCH_ID);
    if (owned) {
      FieldNode field = findField(node, MASK_FIELD);
      if (field == null || !(field.value instanceof Integer previous))
        return Match.incompatible("Missing Market plan mask");
      int selected = selectIteration(node, previous);
      requireMarketAdvancePlanMask(node, selected);
      requireMarketAdvancePlanPostcondition(node, selected);
      return Match.alreadyApplied("Market.advance unified patch-plan postcondition matches mask=" + selected);
    }
    if (findField(node, MASK_FIELD) != null) {
      return Match.incompatible("Market.advance plan mask exists without the ownership marker");
    }

    return Match.plan(inspectMarketAdvancePatchPlan(node));
  }

  private int selectIteration(ClassNode node, int previous) {
    if ((previous & MARKET_ADVANCE_FEATURE_ITERATION) == 0) MarketAdvanceIteration.requireAbsent(node);
    if ((requestedMask & MARKET_ADVANCE_FEATURE_ITERATION) == 0) return requestedMask;
    var selection = new ComponentSelection(node, requestedMask, previous);
    selection.prerequisite(requestedMask & ~MARKET_ADVANCE_FEATURE_ITERATION);
    selection.consider(MARKET_ADVANCE_FEATURE_ITERATION, new MarketAdvanceIteration());
    return selection.finish(MARKET_ADVANCE_PLAN_PATCH_ID);
  }

  @Override
  public PatchReport mutate(Plan plan) {
    ClassNode node = plan.node();
    ClassNode planned = readClass(plan.plannedBytes());
    if (!node.name.equals(planned.name)) { throw mismatch("Market.advance plan candidate owner changed"); }
    // Components in this plan add or modify only fields and methods. Commit
    // those two class sections together; all other class metadata remains
    // exactly as supplied by the JVM.
    node.fields.clear();
    node.fields.addAll(planned.fields);
    node.methods.clear();
    node.methods.addAll(planned.methods);
    node.fields
        .add(new FieldNode(Opcodes.ASM8, marketAdvancePlanMaskAccess(), MASK_FIELD, "I", null, plan.featureMask()));
    PatchReport report = plan.report();
    report.add("unified Market.advance plan", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    requireMarketAdvancePlanMask(node, plan.featureMask());
    requireMarketAdvancePlanPostcondition(node, plan.featureMask());
  }

  private Plan inspectMarketAdvancePatchPlan(ClassNode incoming) {
    // Prove the existing components against the incoming state. Iteration is
    // inspected separately because it requires the installed snapshot producers.
    requireMarketAdvanceComponentVanilla(incoming, persistentSnapshots, "persistent snapshots");
    requireMarketAdvanceComponentVanilla(incoming, commodityTemporal, "commodity temporal loop");
    requireMarketAdvanceComponentVanilla(incoming, entryObservation, "entry observation");
    requireMarketAdvanceComponentVanilla(incoming, schedulerBoundary, "scheduler semantic boundary");

    // Build the complete candidate on an isolated ClassNode. The live
    // candidate supplied to apply() remains read-only throughout planning.
    // The resulting fields/methods are committed together only after every
    // requested component has succeeded.
    ClassNode planned = readClass(writeClass(incoming));
    PatchReport combined = new PatchReport();
    if ((requestedMask & MARKET_ADVANCE_FEATURE_PERSISTENT_SNAPSHOTS) != 0) {
      PatchReport component = persistentSnapshots.apply(planned);
      combined.add("persistent snapshots", component.total);
    }
    if ((requestedMask & MARKET_ADVANCE_FEATURE_COMMODITY_TEMPORAL) != 0) {
      PatchReport component = commodityTemporal.apply(planned);
      combined.add("commodity temporal loop", component.total);
    }
    if ((requestedMask & MARKET_ADVANCE_FEATURE_ENTRY_OBSERVATION) != 0) {
      PatchReport component = entryObservation.apply(planned);
      combined.add("entry observation", component.total);
    }
    if ((requestedMask & MARKET_ADVANCE_FEATURE_SCHEDULER_SEMANTICS) != 0) {
      PatchReport component = schedulerBoundary.apply(planned);
      combined.add("scheduler semantic boundary", component.total);
    }
    if ((requestedMask & MARKET_ADVANCE_FEATURE_ITERATION) != 0) {
      // Refresh maxStack after the commodity edit and make subsequent frames
      // independent of the four iterator loops before analyzing their locals.
      planned = readClassExpanded(writeClass(planned));
    }
    int selected = selectIteration(planned, 0);
    if ((selected & MARKET_ADVANCE_FEATURE_ITERATION) != 0) {
      PatchReport component = structured(new MarketAdvanceIteration()).apply(planned);
      combined.add("market iteration", component.total);
    }
    return new Plan(incoming, selected, writeClass(planned), combined);
  }

  private void requireMarketAdvancePlanPostcondition(ClassNode node, int mask) {
    requireMarketAdvanceComponentState(node, (mask & MARKET_ADVANCE_FEATURE_PERSISTENT_SNAPSHOTS) != 0,
        persistentSnapshots, "persistent snapshots");
    boolean iteration = (mask & MARKET_ADVANCE_FEATURE_ITERATION) != 0;
    boolean commodity = (mask & MARKET_ADVANCE_FEATURE_COMMODITY_TEMPORAL) != 0;
    if (iteration && !commodity) {
      // Probe the intact commodity loop without attempting its frame repair, which
      // targets the industry iterator frame retired by the final component.
      if (new MarketCommodityTemporalFastPath().match(node).plan == null)
        throw mismatch("Market iteration did not preserve the original commodity loop");
    } else {
      requireMarketAdvanceComponentState(node, commodity, commodityTemporal, "commodity temporal loop");
    }
    requireMarketAdvanceComponentState(node, (mask & MARKET_ADVANCE_FEATURE_ENTRY_OBSERVATION) != 0, entryObservation,
        "entry observation");
    requireMarketAdvanceComponentState(node, (mask & MARKET_ADVANCE_FEATURE_SCHEDULER_SEMANTICS) != 0,
        schedulerBoundary, "scheduler semantic boundary");
    if (iteration) MarketAdvanceIteration.requireApplied(node);
    else MarketAdvanceIteration.requireAbsent(node);
  }

  private static void requireMarketAdvanceComponentVanilla(ClassNode incoming, PatchAction component, String label) {
    ClassNode probe = readClass(writeClass(incoming));
    try {
      PatchReport report = component.apply(probe);
      if (report.total <= 0) { throw mismatch("Market.advance " + label + " probe reported no sites"); }
    } catch (AlreadyPatchedException ex) {
      throw mismatch("Market.advance " + label + " is already hook-shaped without unified ownership");
    }
  }

  private static void requireMarketAdvanceComponentState(ClassNode node, boolean enabled, PatchAction component,
      String label) {
    ClassNode probe = readClass(writeClass(node));
    try {
      PatchReport report = component.apply(probe);
      if (enabled) {
        throw mismatch("enabled Market.advance " + label + " remains patchable after unified commit: " + report);
      }
      if (report.total <= 0) {
        throw mismatch("disabled Market.advance " + label + " vanilla probe reported no sites");
      }
    } catch (AlreadyPatchedException ex) {
      if (!enabled) { throw mismatch("disabled Market.advance " + label + " is present in the unified post-state"); }
    }
  }

  private static void rejectLegacyMarketAdvanceMarkers(ClassNode node) {
    for (String legacy : List.of("economyPersistentSnapshots", "commodityTemporalFastPath", "directMarketObservation",
        "marketScheduler", "marketIteration")) {
      if (hasPatchMarker(node, legacy)) {
        throw mismatch("legacy split Market.advance ownership marker is present: " + legacy);
      }
    }
  }

  private static int marketAdvancePlanMaskAccess() {
    return Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;
  }

  private static void requireMarketAdvancePlanMask(ClassNode node, int expectedMask) {
    FieldNode mask = findField(node, MASK_FIELD);
    if (mask == null || !"I".equals(mask.desc) || mask.access != marketAdvancePlanMaskAccess() || mask.signature != null
        || !(mask.value instanceof Integer value) || value != expectedMask) {
      throw mismatch("Market.advance plan feature mask changed; expected=" + expectedMask);
    }
  }
}
