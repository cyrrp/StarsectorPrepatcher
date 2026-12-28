package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.templateBody;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.List;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Narrow the id lists. The game still parses the clauses, tests the tags and publishes the results. */
public final class FactionTagIndex implements StructuredPatch<FactionTagIndex.Plan> {
  public static final String ID = "factionTagIndex";
  private static final String INDEX = "com/fs/starfarer/api/StarsectorPrepatcherFactionTagIndex";
  private static final String LOAD = "(Lcom/fs/starfarer/loading/ResourceLoaderState;)V";
  private static final String STRING = "Ljava/lang/String;";
  private static final String LIST = "Ljava/util/List;";
  private static final String COLLECTION = "Ljava/util/Collection;";
  private static final String CLAUSE = "(Lorg/json/JSONObject;" + STRING + STRING + "ZL";
  private static final String FILTER = "(" + LIST + LIST + STRING + "L" + INDEX + ";)" + LIST;
  private static final String FREQUENCY = "(" + COLLECTION + STRING + "L" + INDEX + ";)" + COLLECTION;
  private static final String HELPER = "spp$addFactionSpecs";
  private static final List<String> KEYS = List.of("shipsWhenImporting", "knownShips", "priorityShips", "knownFighters",
      "priorityFighters", "knownWeapons", "priorityWeapons", "knownHullMods");
  private static final List<String> KINDS =
      List.of("hulls", "hulls", "hulls", "fighters", "fighters", "weapons", "weapons", "hullMods");

  record Plan(LoaderLocal pass, List<MethodInsnNode> sites, MethodNode helper, MethodInsnNode hulls, int tag) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    var expanded = readClassExpanded(writeClass(node));
    var clause = only(expanded.methods.stream()
        .filter(m -> m.desc.startsWith(CLAUSE + node.name + "$") && m.desc.endsWith(";)V") && !m.name.equals(HELPER))
        .toList(), "faction clause parser");
    var copy = filtered(clause);
    var installed = expanded.methods.stream().filter(m -> m.name.equals(HELPER)).toList();
    boolean patched = !installed.isEmpty();
    if (patched) {
      var helper = only(installed, HELPER);
      if (helper.access != copy.access || !helper.desc.equals(copy.desc)
          || !templateBody(helper).equals(templateBody(copy)))
        throw mismatch("changed faction clause helper");
    }
    var pass = only(expanded.methods.stream()
        .filter(m -> m.desc.equals(LOAD)
            && !calls(m, INVOKESTATIC, node.name, patched ? HELPER : clause.name, patched ? copy.desc : clause.desc)
                .isEmpty())
        .toList(), "faction population pass");
    if ((pass.access & ACC_STATIC) == 0) throw mismatch("expected static population pass");
    var local = new LoaderLocal(node, expanded.methods.indexOf(pass), pass, INDEX);
    int index = patched ? local.verify(9) : -1;
    var plain = calls(pass, INVOKESTATIC, node.name, clause.name, clause.desc);
    var hooks = calls(pass, INVOKESTATIC, node.name, HELPER, copy.desc);
    requireCount("original faction clauses", plain.size(), patched ? 0 : KEYS.size());
    requireCount("filtered faction clauses", hooks.size(), patched ? KEYS.size() : 0);
    var sites = patched ? hooks : plain;
    var map = only(calls(pass, INVOKEVIRTUAL, null, "getTagFrequency", "()Ljava/util/Map;"), "tag frequency");
    int factionSlot = requireVar(previousMeaningful(map), ALOAD, "frequency owner").var;
    for (int i = 0; i < sites.size(); i++) {
      if (sites.get(i).itf) throw mismatch("faction clause invoked as an interface");
      var before = previousMeaningful(sites.get(i));
      if (patched) {
        requireVar(before, ALOAD, index, "faction clause index");
        before = previousMeaningful(before);
      }
      var ctor = asMethod(before, "faction receiver");
      var faction = requireVar(previousMeaningful(ctor), ALOAD, "faction");
      var dup = previousMeaningful(faction);
      var allocation = previousMeaningful(dup);
      var base = previousMeaningful(allocation);
      var kind = previousMeaningful(base);
      var key = previousMeaningful(kind);
      if (ctor.getOpcode() != INVOKESPECIAL || !"<init>".equals(ctor.name)
          || !ctor.owner.equals(node.name + "$" + (18 + i)) || faction.var != factionSlot
          || !ctor.desc.equals("(L" + map.owner + ";)V") || dup.getOpcode() != DUP
          || !(allocation instanceof TypeInsnNode type) || type.getOpcode() != NEW || !type.desc.equals(ctor.owner)
          || base.getOpcode() != ICONST_0 || !isStringLdc(kind, KINDS.get(i)) || !isStringLdc(key, KEYS.get(i))
          || hasExternalControlFlowEntry(pass, key, sites.get(i)))
        throw mismatch("unexpected faction clause " + KEYS.get(i));
    }

    var hulls = only(calls(pass, INVOKESTATIC, null, null, "()" + COLLECTION), "hull frequency source");
    var test = only(calls(pass, INVOKEVIRTUAL, null, "hasTag", "(" + STRING + ")Z"), "hull tag");
    int tag = requireVar(previousMeaningful(test), ALOAD, "hull frequency tag").var;
    requireVar(nextMeaningful(map), ALOAD, tag, "frequency map key");
    var next = nextMeaningful(hulls);
    requireCount("frequency index", countCalls(pass, INVOKESTATIC, INDEX, "frequency", FREQUENCY), patched ? 1 : 0);
    if (patched) {
      requireVar(next, ALOAD, tag, "frequency tag");
      requireVar(nextMeaningful(next), ALOAD, index, "frequency index");
      var filter = asMethod(nextMeaningful(nextMeaningful(next)), "frequency candidates");
      requireCall(filter, INVOKESTATIC, INDEX, "frequency", FREQUENCY, "frequency candidates");
      next = nextMeaningful(filter);
    } else if (countNew(pass, INDEX) != 0) throw mismatch("partial faction index");
    requireCall(asMethod(next, "hull iterator"), INVOKEINTERFACE, "java/util/Collection", "iterator",
        "()Ljava/util/Iterator;", "hull frequency iteration");
    var code = pass.instructions;
    if (code.indexOf(map) >= code.indexOf(hulls) || code.indexOf(hulls) >= code.indexOf(test)
        || code.indexOf(test) >= code.indexOf(sites.get(0)) || hasExternalControlFlowEntry(pass, hulls, next))
      throw mismatch("unexpected faction frequency loop");
    // The hull registry also supplies the typed hull lookup. Identify it without platform-specific names.
    var hullType = Type.getObjectType(test.owner);
    if (countCalls(node, INVOKESTATIC, hulls.owner, hulls.name, hulls.desc) < 2
        || countCalls(node, INVOKESTATIC, hulls.owner, null, "(" + STRING + ")" + hullType.getDescriptor()) == 0)
      throw mismatch("unrecognized hull id registry");
    var frequency = LoaderLoop.read((MethodInsnNode) next, "hull frequency");
    var id = nextMeaningful(frequency.body());
    requireVar(id, ALOAD, frequency.value(), "hull id");
    var lookup = asMethod(nextMeaningful(id), "hull lookup");
    requireCall(lookup, INVOKESTATIC, node.name, lookup.name, "(Ljava/lang/Class;" + STRING + ")Ljava/lang/Object;",
        "hull lookup");
    if (!"java/lang/String".equals(frequency.type()) || !(frequency.body() instanceof LdcInsnNode literal)
        || !hullType.equals(literal.cst) || !(nextMeaningful(lookup) instanceof TypeInsnNode cast)
        || cast.getOpcode() != CHECKCAST || !test.owner.equals(cast.desc))
      throw mismatch("frequency hull type");
    var spec = requireVar(nextMeaningful(cast), ASTORE, "frequency hull");
    requireVar(nextMeaningful(spec), ALOAD, spec.var, "frequency hull check");
    var skip = requireJump(nextMeaningful(test), IFEQ, "nonmatching frequency");
    if (nextMeaningful(nextMeaningful(spec)) != previousMeaningful(test)
        || nextMeaningful(skip.label) != frequency.test() || hasExternalControlFlowEntry(pass, frequency.body(), skip))
      throw mismatch("hull tag condition");
    requireVar(nextMeaningful(skip), ALOAD, factionSlot, "frequency destination");
    requireCall(asMethod(nextMeaningful(nextMeaningful(skip)), "hull frequencies"), INVOKEVIRTUAL, map.owner,
        "getHullFrequency", "()Ljava/util/Map;", "hull frequency map");
    return patched ? Match.alreadyApplied("verified faction clauses and hull frequency index")
        : Match.plan(new Plan(local, sites, copy, hulls, tag));
  }

  private static MethodNode filtered(MethodNode source) {
    var copy = LoaderLocal.withIndex(source, HELPER, INDEX, 5);
    String receiver = source.desc.substring(CLAUSE.length(), source.desc.length() - 3);
    var lists = calls(copy, INVOKEINTERFACE, receiver, null, "()" + LIST);
    requireCount("tag and base specification lists", lists.size(), 2);
    var ids = lists.get(0);
    requireVar(previousMeaningful(ids), ALOAD, 4, "faction tag callback");
    var iterator = asMethod(nextMeaningful(ids), "specification iterator");
    requireCall(iterator, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;", "specification ids");
    var add = only(calls(copy, INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z"), "tag list");
    var get = asMethod(previousMeaningful(add), "tag string");
    requireCall(get, INVOKEVIRTUAL, "org/json/JSONArray", "getString", "(I)" + STRING, "tag string");
    var tags = requireVar(previousMeaningful(previousMeaningful(previousMeaningful(get))), ALOAD, "parsed tags");
    var tests = calls(copy, INVOKEINTERFACE, receiver, null, "(" + STRING + STRING + ")Z");
    requireCount("tag and base comparisons", tests.size(), 2);
    var check = tests.get(0);
    if (!isStringLdc(previousMeaningful(tests.get(1)), "base_bp") || !tests.get(1).name.equals(check.name))
      throw mismatch("expected the original base tag check");
    var positions = calls(copy, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    requireCount("id, tag and base iterations", positions.size(), 3);
    var outer = LoaderLoop.read(iterator, "faction id");
    var inner = LoaderLoop.read(positions.get(1), "faction tag");
    requireVar(outer.body(), ALOAD, tags.var, "tag list");
    requireVar(inner.body(), ALOAD, 4, "tag callback");
    var matchId = nextMeaningful(inner.body());
    requireVar(matchId, ALOAD, outer.value(), "tested id");
    requireVar(nextMeaningful(matchId), ALOAD, inner.value(), "tested tag");
    var skip = requireJump(nextMeaningful(check), IFEQ, "tag not present");
    var accept = nextMeaningful(skip);
    requireVar(accept, ALOAD, 4, "add callback");
    requireVar(nextMeaningful(accept), ALOAD, outer.value(), "accepted id");
    var publish = asMethod(nextMeaningful(nextMeaningful(accept)), "add id");
    requireCall(publish, INVOKEINTERFACE, receiver, publish.name, "(" + STRING + ")V", "add id");
    var leave = requireJump(previousMeaningful(inner.test()), GOTO, "done with this id");
    if (!"java/lang/String".equals(outer.type()) || !outer.type().equals(inner.type())
        || nextMeaningful(outer.body()) != positions.get(1) || nextMeaningful(nextMeaningful(matchId)) != check
        || nextMeaningful(skip.label) != inner.test() || inner.exit() != outer.test()
        || nextMeaningful(leave.label) != outer.test()
        || hasExternalControlFlowEntry(copy, outer.body(), previousMeaningful(inner.exit())))
      throw mismatch("unexpected faction id or tag selection");
    var code = copy.instructions;
    if (code.indexOf(add) >= code.indexOf(ids) || code.indexOf(ids) >= code.indexOf(check)
        || code.indexOf(check) >= code.indexOf(lists.get(1)) || hasExternalControlFlowEntry(copy, ids, iterator))
      throw mismatch("unexpected faction iteration order");
    var filter = new InsnList();
    filter.add(new VarInsnNode(ALOAD, tags.var));
    filter.add(new VarInsnNode(ALOAD, 2));
    filter.add(new VarInsnNode(ALOAD, 5));
    filter.add(new MethodInsnNode(INVOKESTATIC, INDEX, "select", FILTER, false));
    code.insert(ids, filter);
    return copy;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    int index = plan.pass.install();
    var code = plan.pass.body().instructions;
    for (var site : plan.sites) {
      code.insertBefore(site, new VarInsnNode(ALOAD, index));
      site.name = HELPER;
      site.desc = plan.helper.desc;
    }
    var frequency = new InsnList();
    frequency.add(new VarInsnNode(ALOAD, plan.tag));
    frequency.add(new VarInsnNode(ALOAD, index));
    frequency.add(new MethodInsnNode(INVOKESTATIC, INDEX, "frequency", FREQUENCY, false));
    code.insert(plan.hulls, frequency);
    plan.pass.owner().methods.add(plan.helper);
    var report = new PatchReport();
    report.add("faction tag clauses", plan.sites.size());
    report.add("hull frequency", 1);
    return report;
  }
}
