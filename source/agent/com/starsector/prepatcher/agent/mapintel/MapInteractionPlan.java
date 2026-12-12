package com.starsector.prepatcher.agent.mapintel;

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
import com.starsector.prepatcher.agent.patch.AlreadyPatchedException;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.ComponentSelection;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;

/**
 * Select independently valid Intel callback and hit-test scratch sites on the incoming map panel.
 * Apply the callback first, then the scratch changes in place, and revalidate the selected mask.
 */
public final class MapInteractionPlan implements StructuredPatch<MapInteractionPlan.Plan> {
  private static final String MASK_FIELD = "smo$mapInteractionPlanMask";

  private final int requestedMask;
  private final StructuredPatch<?> intelCallbackCache;
  private final StructuredPatch<?> hitTest;

  public MapInteractionPlan(int requestedMask) {
    this.requestedMask = requestedMask;
    this.intelCallbackCache = new IntelMapLocationCache(1);
    this.hitTest = new MapHitTest();
  }

  record Plan(ClassNode node, int featureMask, byte[] plannedBytes, PatchReport report) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    if (requestedMask == 0) { return Match.incompatible("A map-interaction plan has an empty feature mask"); }
    rejectLegacyMapInteractionMarkers(node);

    boolean owned = hasPatchMarker(node, MAP_INTERACTION_PLAN_PATCH_ID);
    FieldNode field = findField(node, MASK_FIELD);
    if (!owned && field != null) return Match.incompatible("map-interaction mask exists without ownership");
    int previous = owned && field != null && field.value instanceof Integer value ? value : 0;
    if (owned && previous == 0) return Match.incompatible("Missing or empty map-interaction mask");
    rejectUnownedState(node, previous);
    ComponentSelection components = new ComponentSelection(node, requestedMask, previous);
    components.consider(MAP_INTERACTION_FEATURE_INTEL_CALLBACK_CACHE, intelCallbackCache, "map.input", "map.input.location");
    components.consider(MAP_INTERACTION_FEATURE_HIT_TEST, hitTest, "map.input", "map.input.hit", "map.render");
    int selected = components.finish(MAP_INTERACTION_PLAN_PATCH_ID);
    if (owned) {
      requireMapInteractionPlanMask(node, selected);
      requireMapInteractionPlanPostcondition(node, selected);
      return Match.alreadyApplied("map-interaction postcondition matches mask=" + selected);
    }
    return Match.plan(inspectMapInteractionPlan(node, selected));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    ClassNode node = plan.node();
    ClassNode planned = readClass(plan.plannedBytes());
    if (!node.name.equals(planned.name)) { throw mismatch("A map-interaction plan candidate owner changed"); }
    // Commit the candidate without replacing unrelated class metadata.
    node.fields.clear();
    node.fields.addAll(planned.fields);
    node.methods.clear();
    node.methods.addAll(planned.methods);
    node.fields
        .add(new FieldNode(Opcodes.ASM8, mapInteractionPlanMaskAccess(), MASK_FIELD, "I", null, plan.featureMask()));
    PatchReport report = plan.report();
    report.add("unified A map-interaction plan", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    requireMapInteractionPlanMask(node, plan.featureMask());
    requireMapInteractionPlanPostcondition(node, plan.featureMask());
  }

  private Plan inspectMapInteractionPlan(ClassNode incoming, int requestedMask) {
    ClassNode planned = readClass(writeClass(incoming));
    PatchReport combined = new PatchReport();
    if ((requestedMask & MAP_INTERACTION_FEATURE_INTEL_CALLBACK_CACHE) != 0) {
      PatchReport component = structured(intelCallbackCache).apply(planned);
      combined.add("Intel map-location callback cache", component.total);
    }
    if ((requestedMask & MAP_INTERACTION_FEATURE_HIT_TEST) != 0) {
      PatchReport component = structured(hitTest).apply(planned);
      combined.add("map hit test", component.total);
    }
    return new Plan(incoming, requestedMask, writeClass(planned), combined);
  }

  private void requireMapInteractionPlanPostcondition(ClassNode node, int mask) {
    rejectUnownedState(node, mask);
    if ((mask & MAP_INTERACTION_FEATURE_INTEL_CALLBACK_CACHE) != 0) requirePatched(node, intelCallbackCache);
    if ((mask & MAP_INTERACTION_FEATURE_HIT_TEST) != 0) requirePatched(node, hitTest);
  }

  private static void rejectUnownedState(ClassNode node, int mask) {
    if ((mask & MAP_INTERACTION_FEATURE_INTEL_CALLBACK_CACHE) == 0)
      ComponentSelection.rejectHooks(node, "getMapLocationCached");
    if (node.methods.stream().anyMatch(m -> m.name.equals("smo$originalHitTest")))
      throw mismatch("legacy hit-test wrapper body");
    ComponentSelection.rejectHooks(node, "hitTestCached");
    if ((mask & MAP_INTERACTION_FEATURE_HIT_TEST) == 0)
      ComponentSelection.rejectHooks(node, "borrowHitList", "borrowHitPoint", "beginScratchScope", "endScratchScope");
  }

  private static void requirePatched(ClassNode node, StructuredPatch<?> patch) {
    try {
      if (!patch.match(node).alreadyApplied) throw mismatch("Incomplete " + patch.getClass().getSimpleName());
    } catch (AlreadyPatchedException complete) {
      // Legacy matchers signal a verified post-state directly.
    }
  }

  private static void rejectLegacyMapInteractionMarkers(ClassNode node) {
    for (String legacy : List.of("intelCallbackCache", "mapHitTest")) {
      if (hasPatchMarker(node, legacy)) {
        throw mismatch("legacy split A map-interaction marker is present: " + legacy);
      }
    }
  }

  private static int mapInteractionPlanMaskAccess() {
    return Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;
  }

  private static void requireMapInteractionPlanMask(ClassNode node, int expectedMask) {
    FieldNode mask = findField(node, MASK_FIELD);
    if (mask == null || !"I".equals(mask.desc) || mask.access != mapInteractionPlanMaskAccess()
        || mask.signature != null || !(mask.value instanceof Integer value) || value != expectedMask) {
      throw mismatch("A map-interaction plan feature mask changed; expected=" + expectedMask);
    }
  }
}
