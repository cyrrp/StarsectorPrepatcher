package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.makeStatic;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

/** Narrow the substring search only after AoTD misses the hull's ordinary variant list. */
public final class AoTDProductionVariants implements StructuredPatch<AoTDProductionVariants.Plan> {
  public static final String TARGET = "data/kaysaar/aotd/tot/produciton/specs/AoTDProductionSpecManager";
  public static final String ID = "aotdProductionVariants";
  private static final String TEMPLATE = "com/starsector/prepatcher/agent/templates/ProductionVariantTemplate";
  private static final String API = "com/fs/starfarer/api/";
  private static final String SETTINGS = API + "SettingsAPI", HULL = API + "combat/ShipHullSpecAPI";
  private static final String INDEX = "java/util/IdentityHashMap";
  private static final String LIST = "java/util/List", ITER = "java/util/Iterator";
  private static final String HELPER = "spp$variantCandidates";
  private static final String DESC = "(L" + SETTINGS + ";L" + HULL + ";L" + INDEX + ";)Ljava/util/List;";

  record Plan(LoaderLocal build, MethodInsnNode variants, MethodNode helper) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    var method = requireMethod(node, "generateSpecsForAllStuff", "()V");
    if (!TARGET.equals(node.name) || method.access != (ACC_STATIC | ACC_PUBLIC)) throw mismatch("production loader");
    var template = loadOwnedTemplate(TEMPLATE, "/" + TEMPLATE + ".class", ID);
    var helper = cloneAndRemapOwnedTemplateMethod(requireMethod(template, HELPER, DESC), TEMPLATE, TARGET, ID);
    helper.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
    var installed = node.methods.stream().filter(m -> m.name.equals(HELPER)).toList();
    boolean patched = !installed.isEmpty();
    if (patched) {
      var existing = only(installed, HELPER);
      if (existing.access != helper.access || !existing.desc.equals(DESC)
          || !templateBody(existing).equals(templateBody(helper)))
        throw mismatch("production variant helper");
    }
    var build = LoaderLocal.expand(node, method, INDEX);
    var m = build.body();
    int index = patched ? build.verify(1) : -1;
    requireCount("production query", countCalls(m, INVOKEINTERFACE, SETTINGS, "getAllVariantIds", "()Ljava/util/List;"),
        patched ? 0 : 1);
    requireCount("production index", countCalls(m, INVOKESTATIC, TARGET, HELPER, DESC), patched ? 1 : 0);
    var specs = only(calls(m, INVOKEINTERFACE, SETTINGS, "getAllShipHullSpecs", "()Ljava/util/List;"), "hull list");
    var c = new LoaderCursor(ID, nextMeaningful(specs));
    c.call(INVOKEINTERFACE, LIST, "iterator", "()Ljava/util/Iterator;");
    c.local(ASTORE, 0);
    var outer = c.local(ALOAD, 0);
    c.call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
    var exit = c.target(IFEQ);
    c.element(0, HULL, 1);
    var map = only(calls(m, INVOKEINTERFACE, SETTINGS, "getHullIdToVariantListMap", "()L" + API + "util/ListMap;"),
        "direct variant lookup");
    if (m.instructions.indexOf(map) < m.instructions.indexOf(c.next)
        || m.instructions.indexOf(map) >= m.instructions.indexOf(exit))
      throw mismatch("production hull loop");
    for (var n = c.next; n != map; n = nextMeaningful(n))
      if (n instanceof VarInsnNode v && v.var == 1 && v.getOpcode() != ALOAD) throw mismatch("production hull changed");

    c = new LoaderCursor(ID, nextMeaningful(map));
    c.local(ALOAD, 1);
    c.call(INVOKEINTERFACE, HULL, "getHullId", "()Ljava/lang/String;");
    c.call(INVOKEVIRTUAL, API + "util/ListMap", "get", "(Ljava/lang/Object;)Ljava/util/List;");
    c.call(INVOKEINTERFACE, LIST, "isEmpty", "()Z");
    var accept = c.target(IFEQ);
    c.take(ICONST_0);
    c.local(ISTORE, 2);
    c.call(INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";");
    MethodInsnNode query;
    if (patched) {
      c.local(ALOAD, 1);
      c.local(ALOAD, index);
      query = c.call(INVOKESTATIC, TARGET, HELPER, DESC);
    } else {
      query = c.call(INVOKEINTERFACE, SETTINGS, "getAllVariantIds", "()Ljava/util/List;");
    }
    c.call(INVOKEINTERFACE, LIST, "iterator", "()Ljava/util/Iterator;");
    c.local(ASTORE, 3);
    var inner = c.local(ALOAD, 3);
    c.call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
    var done = c.target(IFEQ);
    c.element(3, "java/lang/String", 4);
    c.local(ALOAD, 4);
    c.local(ALOAD, 1);
    c.call(INVOKEINTERFACE, HULL, "getHullId", "()Ljava/lang/String;");
    c.call(INVOKEVIRTUAL, "java/lang/String", "contains", "(Ljava/lang/CharSequence;)Z");
    var next = c.target(IFEQ);
    c.take(ICONST_1);
    c.local(ISTORE, 2);
    c.edge(GOTO, done);
    c.at(next);
    c.edge(GOTO, inner);
    c.at(done);
    c.local(ILOAD, 2);
    c.edge(IFNE, accept);
    var skip = c.next;
    c.edge(GOTO, outer);
    c.at(accept);
    requireField(accept, GETSTATIC, TARGET, "shipProdSpecs", "Ljava/util/LinkedHashMap;", ID);
    if (hasExternalControlFlowEntry(m, map, skip)) throw mismatch("external entry into variant search");
    return patched ? Match.alreadyApplied("verified production substring index and direct hull lookup")
        : Match.plan(new Plan(build, query, helper));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    int index = plan.build.install();
    var code = plan.build.body().instructions;
    code.insertBefore(plan.variants, new VarInsnNode(ALOAD, 1));
    code.insertBefore(plan.variants, new VarInsnNode(ALOAD, index));
    makeStatic(plan.variants, TARGET, HELPER, DESC);
    plan.build.owner().methods.add(plan.helper);
    var report = new PatchReport();
    report.add("production variant index", 1);
    return report;
  }
}
