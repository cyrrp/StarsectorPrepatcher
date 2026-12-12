package com.starsector.prepatcher.agent.campaign;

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
import com.starsector.prepatcher.agent.patch.ComponentSelection;
import com.starsector.prepatcher.agent.patch.AlreadyPatchedException;

/**
 * Owns the CampaignEngine.advance post-listener boundary: the one-shot
 * post-load entity-index repair and the incremental repository-listener
 * refresh share the readdChangeListeners() call site. The two independently
 * configurable members are inspected against the same incoming class, applied
 * to an isolated candidate in one explicit order, and validated by one
 * combined postcondition. No member marker is emitted.
 *
 * <p>The members compose at the boundary: the repair anchors its guarded
 * rebuild immediately after the listener call, and the throttle rewrites that
 * call in place. Both member matchers recognize the other's post-state, so the
 * plan order is an implementation detail of one transaction; nothing outside
 * it can observe or depend on it.
 */
public final class CampaignListenerPlan implements StructuredPatch<CampaignListenerPlan.Plan> {
  private static final String MASK_FIELD = "smo$campaignListenerPlanMask";

  private final int requestedMask;
  private final StructuredPatch<?> entityIndexRepair;
  private final StructuredPatch<?> listenerThrottle;

  public CampaignListenerPlan(int requestedMask) {
    this.requestedMask = requestedMask;
    this.entityIndexRepair = new EntityLookupIndexRepair();
    this.listenerThrottle = new CampaignListenerThrottle();
  }

  record Plan(ClassNode node, int featureMask, byte[] plannedBytes, PatchReport report) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (requestedMask == 0) { return Match.incompatible("CampaignEngine listener plan has an empty feature mask"); }
    rejectLegacyCampaignListenerMarkers(node);

    boolean owned = hasPatchMarker(node, CAMPAIGN_LISTENER_PLAN_PATCH_ID);
    FieldNode field = findField(node, MASK_FIELD);
    if (!owned && field != null) return Match.incompatible("listener mask exists without ownership");
    int previous = owned && field != null && field.value instanceof Integer value ? value : 0;
    if (owned && previous == 0) return Match.incompatible("Missing or empty listener mask");
    rejectUnownedState(node, previous);
    ComponentSelection components = new ComponentSelection(node, requestedMask, previous);
    components.consider(CAMPAIGN_LISTENER_FEATURE_ENTITY_INDEX_REPAIR, entityIndexRepair, "campaign.advance");
    components.consider(CAMPAIGN_LISTENER_FEATURE_THROTTLE, listenerThrottle, "campaign.advance");
    int selected = components.finish(CAMPAIGN_LISTENER_PLAN_PATCH_ID);
    if (owned) {
      requireCampaignListenerPlanMask(node, selected);
      requireCampaignListenerPlanPostcondition(node, selected);
      return Match.alreadyApplied("listener postcondition matches mask=" + selected);
    }
    return Match.plan(inspectCampaignListenerPlan(node, selected));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    ClassNode node = plan.node();
    ClassNode planned = readClass(plan.plannedBytes());
    if (!node.name.equals(planned.name)) { throw mismatch("CampaignEngine listener plan candidate owner changed"); }
    // Members in this plan add fields and modify method bodies only. Commit
    // fields and methods together; all other class metadata remains exactly as
    // supplied by the JVM.
    node.fields.clear();
    node.fields.addAll(planned.fields);
    node.methods.clear();
    node.methods.addAll(planned.methods);
    node.fields
        .add(new FieldNode(Opcodes.ASM8, campaignListenerPlanMaskAccess(), MASK_FIELD, "I", null, plan.featureMask()));
    PatchReport report = plan.report();
    report.add("unified CampaignEngine listener plan", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    requireCampaignListenerPlanMask(node, plan.featureMask());
    requireCampaignListenerPlanPostcondition(node, plan.featureMask());
  }

  private Plan inspectCampaignListenerPlan(ClassNode incoming, int requestedMask) {
    // Build the complete candidate on an isolated ClassNode. The live
    // candidate supplied to apply() remains read-only throughout planning.
    // The resulting fields/methods are committed together only after every
    // requested member has succeeded.
    ClassNode planned = readClass(writeClass(incoming));
    PatchReport combined = new PatchReport();
    if ((requestedMask & CAMPAIGN_LISTENER_FEATURE_ENTITY_INDEX_REPAIR) != 0) {
      PatchReport component = structured(entityIndexRepair).apply(planned);
      combined.add("entity-index repair", component.total);
    }
    if ((requestedMask & CAMPAIGN_LISTENER_FEATURE_THROTTLE) != 0) {
      PatchReport component = structured(listenerThrottle).apply(planned);
      combined.add("listener throttle", component.total);
    }
    return new Plan(incoming, requestedMask, writeClass(planned), combined);
  }

  private void requireCampaignListenerPlanPostcondition(ClassNode node, int mask) {
    rejectUnownedState(node, mask);
    if ((mask & CAMPAIGN_LISTENER_FEATURE_ENTITY_INDEX_REPAIR) != 0) requirePatched(node, entityIndexRepair);
    if ((mask & CAMPAIGN_LISTENER_FEATURE_THROTTLE) != 0) requirePatched(node, listenerThrottle);
  }

  private static void rejectUnownedState(ClassNode node, int mask) {
    if ((mask & CAMPAIGN_LISTENER_FEATURE_ENTITY_INDEX_REPAIR) == 0) {
      String field = EntityLookupIndexRepair.ENTITY_LOOKUP_INDEX_REPAIR_FIELD;
      if (findField(node, field) != null) throw mismatch("Unowned entity index readiness field");
      for (var method : node.methods) for (var insn : method.instructions) {
        if (insn instanceof org.objectweb.asm.tree.FieldInsnNode f && f.owner.equals(node.name) && f.name.equals(field))
          throw mismatch("Unowned entity index readiness access");
      }
    }
    if ((mask & CAMPAIGN_LISTENER_FEATURE_THROTTLE) == 0)
      ComponentSelection.rejectHooks(node, "readdChangeListenersIfNeeded");
  }

  private static void requirePatched(ClassNode node, StructuredPatch<?> patch) {
    try {
      if (!patch.match(node).alreadyApplied) throw mismatch("Incomplete " + patch.getClass().getSimpleName());
    } catch (AlreadyPatchedException complete) {
      // Legacy matchers signal a verified post-state directly.
    }
  }

  private static void rejectLegacyCampaignListenerMarkers(ClassNode node) {
    for (String legacy : List.of("entityLookupIndexRepair", "campaignListenerThrottle")) {
      if (hasPatchMarker(node, legacy)) {
        throw mismatch("legacy split CampaignEngine listener marker is present: " + legacy);
      }
    }
  }

  private static int campaignListenerPlanMaskAccess() {
    return Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;
  }

  private static void requireCampaignListenerPlanMask(ClassNode node, int expectedMask) {
    FieldNode mask = findField(node, MASK_FIELD);
    if (mask == null || !"I".equals(mask.desc) || mask.access != campaignListenerPlanMaskAccess()
        || mask.signature != null || !(mask.value instanceof Integer value) || value != expectedMask) {
      throw mismatch("CampaignEngine listener plan feature mask changed; expected=" + expectedMask);
    }
  }
}
