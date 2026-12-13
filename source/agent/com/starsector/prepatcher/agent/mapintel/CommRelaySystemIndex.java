package com.starsector.prepatcher.agent.mapintel;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.CAMPAIGN_ENGINE;
import static com.starsector.prepatcher.agent.PrepatcherTransformer.INTEL_MANAGER;
import static com.starsector.prepatcher.agent.bytecode.Allocations.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.makeStatic;
import static com.starsector.prepatcher.agent.bytecode.Names.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.PatchState;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

/** One player lookup, with ordered hyperspace tags and spatial system candidates in one scratch scope. */
public final class CommRelaySystemIndex implements StructuredPatch<CommRelaySystemIndex.Plan> {
  private static final String FIND = "findNearestCommRelayToReceive";
  private static final String SCOPE = "IntelManager." + FIND;
  private static final String API = "com/fs/starfarer/api/campaign/";
  private static final String TOKEN = API + "SectorEntityToken";
  private static final String POSITION = "()Lorg/lwjgl/util/vector/Vector2f;";
  private static final String INSTANCE = "()L" + CAMPAIGN_ENGINE + ";";
  private static final String HYPER = "com/fs/starfarer/campaign/Hyperspace";
  private static final String TAG_QUERY = "(Ljava/lang/String;)" + LIST_DESC;
  private static final String TAG_HOOK = "(L" + HYPER + ";Ljava/lang/String;)" + LIST_DESC;
  private static final String SYSTEM_HOOK =
      "(L" + CAMPAIGN_ENGINE + ";Lorg/lwjgl/util/vector/Vector2f;FF)" + LIST_DESC;
  private static final String RANGE = "MAX_RANGE_AROUND_SYSTEM";

  record Plan(MethodNode method, MethodInsnNode tags, MethodInsnNode systems) {}

  @Override
  public Match<Plan> match(ClassNode node) {
    if (!INTEL_MANAGER.equals(node.name)) throw mismatch("unexpected comm-relay owner");
    MethodNode method = requireMethod(node, FIND, "(" + ENTITY_TOKEN_DESC + ")" + ENTITY_TOKEN_DESC);
    requirePlayerLookup(node, method);
    boolean patched = scratchScopeState(node.name, method, SCOPE) == PatchState.PATCHED;
    if (!patched) requireScratchScopeInstallable(method, SCOPE);

    MethodInsnNode tags = scan(node, method, patched, HYPER, "getEntitiesWithTag", TAG_QUERY,
        "hyperspaceCommRelays", TAG_HOOK);
    MethodInsnNode systems = scan(node, method, patched, CAMPAIGN_ENGINE, "getStarSystems", "()" + LIST_DESC,
        "commRelayCandidateSystems", SYSTEM_HOOK);
    requireTagQueries(method, tags, systems, patched);
    requireLiveChecks(method, tags, systems);
    requireSystemInputs(method, systems, patched);
    if (!patched) return Match.plan(new Plan(method, tags, systems));
    var code = method.instructions;
    for (var block : method.tryCatchBlocks) {
      if (block.type == null && code.indexOf(block.start) < code.indexOf(tags)
          && code.indexOf(block.end) > code.indexOf(systems)
          && nextMeaningful(block.handler) instanceof MethodInsnNode cleanup
          && callMatches(cleanup, INVOKESTATIC, HOOKS, "endScratchScope", "()V")) {
        return Match.alreadyApplied("comm-relay tag and system indexes with scratch scope");
      }
    }
    throw mismatch("comm-relay scratch handler does not cover both scans");
  }

  private static void requirePlayerLookup(ClassNode node, MethodNode method) {
    if ((method.access & (ACC_PRIVATE | ACC_STATIC)) != ACC_PRIVATE) throw mismatch(SCOPE + " is not private instance");
    MethodNode caller = requireMethod(node, "isPlayerInRangeOfCommRelay", "()Z");
    requireCount("comm-relay callers", countCalls(node, -1, node.name, FIND, null), 1);
    var call = only(calls(caller, INVOKEVIRTUAL, node.name, FIND, method.desc), "player relay lookup");
    var frames = sourceFrames(node.name, caller);
    var fleet = requireSourceMethod(argumentSource(caller, call, frames, 0), INVOKEINTERFACE, API + "SectorAPI",
        "getPlayerFleet", "()L" + API + "CampaignFleetAPI;", "comm-relay player");
    requireSourceMethod(receiverSource(caller, fleet, frames), INVOKESTATIC, "com/fs/starfarer/api/Global",
        "getSector", "()L" + API + "SectorAPI;", "comm-relay sector");
    if (!sourceIsLocal(receiverSource(caller, call, frames), ALOAD, 0)) throw mismatch("comm-relay receiver changed");
  }

  // The scope, both invocations and their consumers must agree, including on repeated application.
  private static MethodInsnNode scan(ClassNode node, MethodNode method, boolean patched, String owner,
      String name, String desc, String hook, String hookDesc) {
    requireCount(name, countCalls(method, -1, owner, name, null), patched ? 0 : 1);
    requireCount(hook, countCalls(node, -1, HOOKS, hook, null), patched ? 1 : 0);
    var site = patched ? only(calls(method, INVOKESTATIC, HOOKS, hook, hookDesc), hook)
        : only(calls(method, INVOKEVIRTUAL, owner, name, desc), name);
    var iterator = asMethod(nextMeaningful(site), name);
    requireCall(iterator, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;", name + " consumer");
    if (site.itf || !iterator.itf) throw mismatch(name + " invocation kind changed");
    return site;
  }

  private static void requireTagQueries(MethodNode method, MethodInsnNode tags, MethodInsnNode systems,
      boolean patched) {
    requireCount("relay tag queries", countCalls(method, -1, null, "getEntitiesWithTag", null), patched ? 2 : 3);
    var system = only(calls(method, INVOKEINTERFACE, API + "StarSystemAPI", "getEntitiesWithTag", TAG_QUERY),
        "system relay tags");
    var local = only(calls(method, INVOKEINTERFACE, API + "LocationAPI", "getEntitiesWithTag", TAG_QUERY),
        "local relay tags");
    requireString(previousMeaningful(system), "comm_relay", "system tag");
    requireString(previousMeaningful(local), "comm_relay", "local tag");
    var tag = previousMeaningful(tags);
    requireString(tag, "comm_relay", "hyperspace tag");
    var location = asMethod(previousMeaningful(tag), "hyperspace source");
    requireCall(location, INVOKEVIRTUAL, CAMPAIGN_ENGINE, "getHyperspace", "()L" + HYPER + ";", SCOPE);
    var engine = asMethod(previousMeaningful(location), "hyperspace engine");
    requireCall(engine, INVOKESTATIC, CAMPAIGN_ENGINE, "getInstance", INSTANCE, SCOPE);
    var branch = requireJump(previousMeaningful(engine), IFEQ, "hyperspace branch");
    var test = asMethod(previousMeaningful(branch), "player location test");
    requireCall(test, INVOKEINTERFACE, TOKEN, "isInHyperspace", "()Z", SCOPE);
    requireVar(previousMeaningful(test), ALOAD, 1, SCOPE);
    var code = method.instructions;
    if (location.itf || engine.itf || !test.itf || !system.itf || !local.itf
        || hasExternalControlFlowEntry(method, previousMeaningful(test), nextMeaningful(tags))
        || code.indexOf(tags) >= code.indexOf(systems) || code.indexOf(systems) >= code.indexOf(system)
        || code.indexOf(system) >= code.indexOf(branch.label) || code.indexOf(branch.label) >= code.indexOf(local)) {
      throw mismatch("comm-relay query order or branch changed");
    }
  }

  private static void requireLiveChecks(MethodNode method, MethodInsnNode tags, MethodInsnNode systems) {
    var memory = calls(method, INVOKEINTERFACE, TOKEN, "getMemoryWithoutUpdate", "()L" + API + "rules/MemoryAPI;");
    var positions = calls(method, INVOKEINTERFACE, TOKEN, "getLocationInHyperspace", POSITION);
    requireCount("relay functionality checks", memory.size(), 3);
    requireCount("player and relay positions", positions.size(), 2);
    requireVar(previousMeaningful(positions.get(0)), ALOAD, 1, "player position");
    requireVar(previousMeaningful(memory.get(0)), ALOAD, 6, "relay memory");
    var flag = nextMeaningful(memory.get(0));
    requireString(flag, "$objectiveNonFunctional", "relay functionality");
    var read = asMethod(nextMeaningful(flag), SCOPE);
    requireCall(read, INVOKEINTERFACE, API + "rules/MemoryAPI", "getBoolean", "(Ljava/lang/String;)Z", SCOPE);
    var functional = requireJump(nextMeaningful(read), IFEQ, "functional relay");
    var position = positions.get(1);
    requireVar(previousMeaningful(position), ALOAD, 6, "relay position");
    var range = onlyField(method, GETSTATIC, INTEL_MANAGER, "MAX_RELAY_RANGE_IN_HYPER_IN_LY", "F", SCOPE);
    var compare = nextMeaningful(range);
    var code = method.instructions;
    if (code.indexOf(memory.get(0)) <= code.indexOf(tags)
        || nextMeaningful(functional.label) != previousMeaningful(position)
        || code.indexOf(position) >= code.indexOf(range) || code.indexOf(range) >= code.indexOf(systems)
        || compare == null || compare.getOpcode() != FCMPG) throw mismatch("live hyperspace relay checks changed");
    requireJump(nextMeaningful(compare), IFGT, "inclusive relay range");
  }

  private static void requireSystemInputs(MethodNode method, MethodInsnNode systems, boolean patched) {
    var frames = sourceFrames(INTEL_MANAGER, method);
    var engine = patched ? argumentSource(method, systems, frames, 0) : receiverSource(method, systems, frames);
    var instance = requireSourceMethod(engine, INVOKESTATIC, CAMPAIGN_ENGINE, "getInstance", INSTANCE,
        "comm-relay CampaignEngine source");
    if (instance.itf || (!patched && nextMeaningful(instance) != systems)) throw mismatch("system scan source changed");
    requireStoredLocalProducer(method, 2, ASTORE, INVOKEINTERFACE, TOKEN,
        "getLocationInHyperspace", POSITION, systems, "comm-relay player location");
    requireFloatLocalProducer(method, 3, systems, "comm-relay hyperspace units-per-light-year");
    requireCount(RANGE, countFields(method, GETSTATIC, INTEL_MANAGER, RANGE, "F"), patched ? 3 : 2);
    if (patched) {
      var range = previousMeaningful(systems);
      requireField(range, GETSTATIC, INTEL_MANAGER, RANGE, "F", SCOPE);
      var units = previousMeaningful(range);
      requireVar(units, FLOAD, 3, SCOPE);
      requireVar(previousMeaningful(units), ALOAD, 2, SCOPE);
      if (nextMeaningful(instance) != previousMeaningful(units)
          || hasExternalControlFlowEntry(method, instance, nextMeaningful(systems))) {
        throw mismatch("comm-relay system hook has alternate inputs");
      }
    }
  }

  @Override
  public PatchReport mutate(Plan plan) {
    MethodNode method = plan.method();
    ensureScratchScope(INTEL_MANAGER, method, SCOPE);
    makeStatic(plan.tags(), HOOKS, "hyperspaceCommRelays", TAG_HOOK);
    method.instructions.insertBefore(plan.systems(), new VarInsnNode(ALOAD, 2));
    method.instructions.insertBefore(plan.systems(), new VarInsnNode(FLOAD, 3));
    method.instructions.insertBefore(plan.systems(), new FieldInsnNode(GETSTATIC, INTEL_MANAGER, RANGE, "F"));
    makeStatic(plan.systems(), HOOKS, "commRelayCandidateSystems", SYSTEM_HOOK);
    method.maxStack = Math.max(method.maxStack, 4);

    PatchReport report = new PatchReport();
    report.add("ordered hyperspace comm-relay tags", 1);
    report.add("ordered hyperspace comm-relay system spatial index", 1);
    return report;
  }

  @Override
  public void verify(Plan plan, ClassNode node) {
    if (!match(node).alreadyApplied) throw mismatch(SCOPE + " combined postcondition failed");
  }
}
