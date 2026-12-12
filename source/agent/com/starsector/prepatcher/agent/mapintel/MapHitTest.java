package com.starsector.prepatcher.agent.mapintel;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import java.util.List;

import static com.starsector.prepatcher.agent.bytecode.Allocations.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Names.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import com.starsector.prepatcher.agent.bytecode.AllocationSpec;
import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.PatchState;
import com.starsector.prepatcher.agent.PrepatcherTransformer;
import com.starsector.prepatcher.agent.patch.StructuredPatch;

/** Replace only the two non-escaping allocations. The game selects a target on every invocation. */
public final class MapHitTest implements StructuredPatch<MapHitTest.Plan> {
  private static final String SCOPE = "A.for";
  private static final String SCRATCH = "A.for hit-test scratch";

  record Plan(String owner, MethodNode original, List<AllocationSpec> specs) {
  }

  private static List<AllocationSpec> specs() {
    return List.of(
        new AllocationSpec("java/util/ArrayList", "(Ljava/util/Collection;)V", "borrowHitList",
            "(Ljava/util/Collection;)Ljava/util/ArrayList;", 1),
        new AllocationSpec("org/lwjgl/util/vector/Vector2f", "(FF)V", "borrowHitPoint",
            "(FF)Lorg/lwjgl/util/vector/Vector2f;", 1));
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    List<AllocationSpec> specs = specs();
    MethodNode original = requireMethod(node, "for", "(FFF)" + ENTITY_TOKEN_DESC);
    PatchState scopeState = scratchScopeState(node.name, original, SCOPE);
    PatchState allocationState = scratchAllocationGroupState(node.name, original, specs, SCRATCH);

    if (containsWriteOrMonitor(original)) {
      return Match.incompatible("hit-test method writes state or uses monitor/invokedynamic operations");
    }
    requireCount("hit-test semantic call count", totalMethodCalls(original),
        scopeState == PatchState.PATCHED ? 54 : 50);
    List<FieldNode> mapFields = fields(node, "L" + PrepatcherTransformer.H + ";");
    requireCount("A map-handler fields", mapFields.size(), 1);
    requireCountAtLeast("hit-test H.getLocation", countCalls(original, Opcodes.INVOKEVIRTUAL, PrepatcherTransformer.H,
        "getLocation", "()Lcom/fs/starfarer/campaign/BaseLocation;"), 1);
    requireCountAtLeast("hit-test H.getFactor",
        countCalls(original, Opcodes.INVOKEVIRTUAL, PrepatcherTransformer.H, "getFactor", "()F"), 1);
    requireCountAtLeast("hit-test H.getIcons",
        countCalls(original, Opcodes.INVOKEVIRTUAL, PrepatcherTransformer.H, "getIcons", "()Ljava/util/LinkedHashMap;"),
        1);

    if (scopeState != allocationState) {
      return Match.incompatible("hit-test method has a mixed scope/allocation state");
    }
    if (scopeState == PatchState.PATCHED) {
      return Match.alreadyApplied("hit-test scratch scope, allocation hooks and semantic contract match");
    }
    requireScratchScopeInstallable(original, SCOPE);
    return Match.plan(new Plan(node.name, original, specs));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    MethodNode original = plan.original();
    installScratchScope(plan.owner(), original, SCOPE);
    int changed = replaceAllocationGroup(plan.owner(), original, plan.specs(), true, SCRATCH);

    PatchReport report = new PatchReport();
    report.add("hit-test scratch allocations", changed);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch("incomplete hit-test scratch transformation");
  }
}
