package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import java.io.IOException;
import java.util.Arrays;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.tree.*;

/** Index the three variant searches only in the ship loop. Public single-ship calls stay live. */
public final class AshLibShipVariants implements StructuredPatch<AshLibShipVariants.Plan> {
  public static final String TARGET = "ashlib/data/plugins/repositories/ShipRenderInfoRepo";
  public static final String ID = "ashLibShipVariants";
  private static final String MISC = "ashlib/data/plugins/misc/AshMisc";
  private static final String API = "com/fs/starfarer/api/", SETTINGS = API + "SettingsAPI";
  private static final String HULL = API + "combat/ShipHullSpecAPI", VARIANT = API + "combat/ShipVariantAPI";
  private static final String INDEX = API + "StarsectorPrepatcherShipVariants";
  private static final String STRING = "Ljava/lang/String;", ARG = "(L" + HULL + ";";
  private static final String SHIP = ARG + ")V", LOOKUP = ARG + ")" + STRING;
  private static final String HELPER = "spp$populateShip", COPY = ARG + "L" + INDEX + ";)V";
  private static final String FIND = ARG + "L" + INDEX + ";Ljava/lang/invoke/MethodHandle;)" + STRING;
  private static final Handle ORIGINAL = new Handle(H_INVOKESTATIC, MISC, "getVaraint", LOOKUP, false);
  private final ClassLoader loader;

  public AshLibShipVariants(ClassLoader loader) {
    this.loader = loader;
  }

  public static boolean visible(ClassLoader loader, ClassLoader runtime) {
    if (!ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)) return false;
    try {
      for (var name : new String[]{INDEX, HULL, API + "Global", SETTINGS, VARIANT})
        if (Class.forName(name.replace('/', '.'), false, loader).getClassLoader() != runtime) return false;
      return true;
    } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
      return false;
    }
  }

  record Plan(LoaderLocal pass, MethodInsnNode site, MethodNode copy) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    var expanded = readClassExpanded(writeClass(node));
    var outer = requireMethod(expanded, "populateRenderInfoRepo", "()V");
    var original = requireMethod(expanded, "populateShip", SHIP);
    if (!TARGET.equals(node.name) || outer.access != (ACC_PUBLIC | ACC_STATIC)
        || original.access != (ACC_PUBLIC | ACC_STATIC))
      throw mismatch("ship render repository");
    var pass = new LoaderLocal(node, expanded.methods.indexOf(outer), outer, INDEX);
    var installed = expanded.methods.stream().filter(m -> HELPER.equals(m.name)).toList();
    boolean patched = !installed.isEmpty();
    int slot = patched ? pass.verify(1) : -1;
    var specs = only(calls(outer, INVOKEINTERFACE, SETTINGS, "getAllShipHullSpecs", "()Ljava/util/List;"), "ships");
    var c = new LoaderCursor(ID, nextMeaningful(specs));
    c.call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    c.local(ASTORE, 0);
    var loop = c.local(ALOAD, 0);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
    var end = c.target(IFEQ);
    c.element(0, HULL, 1);
    c.local(ALOAD, 1);
    if (patched) c.local(ALOAD, slot);
    var site = c.call(INVOKESTATIC, TARGET, patched ? HELPER : "populateShip", patched ? COPY : SHIP);
    c.edge(GOTO, loop);
    c.at(end);
    if (hasExternalControlFlowEntry(outer, loop, site)) throw mismatch("external entry into ship loop");
    requireCount("indexed ship pass", countCalls(node, INVOKESTATIC, TARGET, HELPER, null), patched ? 1 : 0);
    requireCount("original ship pass", countCalls(outer, INVOKESTATIC, TARGET, "populateShip", SHIP), patched ? 0 : 1);
    var copy = indexed(original);
    lookupContract();
    if (!patched) return Match.plan(new Plan(pass, site, copy));
    if (!Arrays.equals(body(only(installed, HELPER)), body(copy))) throw mismatch("changed indexed ship body");
    return Match.alreadyApplied("verified indexed ship pass and original public lookup");
  }

  // Recreate the copy from the untouched public body, including its invokedynamic log and exception handler.
  private static byte[] body(MethodNode method) {
    var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
    writer.visit(V17, ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
    method.accept(writer);
    writer.visitEnd();
    return writer.toByteArray();
  }

  private static MethodNode indexed(MethodNode source) {
    var copy = LoaderLocal.withIndex(source, HELPER, INDEX, 1);
    var calls = calls(copy, INVOKESTATIC, MISC, "getVaraint", LOOKUP);
    requireCount("variant searches", calls.size(), 3);
    var handler = only(copy.tryCatchBlocks, "ship error handling");
    var code = copy.instructions;
    if (!"java/lang/Exception".equals(handler.type)) throw mismatch("ship error type");
    for (var n : code) {
      if (n instanceof FrameNode frame && !HULL.equals(frame.local.get(0))) throw mismatch("ship argument frame");
    }
    for (var site : calls) {
      if (site.itf || code.indexOf(site) <= code.indexOf(handler.start)
          || code.indexOf(site) >= code.indexOf(handler.end))
        throw mismatch("variant lookup outside ship handler");
      var hull = previousMeaningful(site);
      if (site != calls.get(0)) {
        requireCall(asMethod(hull, "base hull"), INVOKEINTERFACE, HULL, "getBaseHull", "()L" + HULL + ";", ID);
        hull = previousMeaningful(hull);
      }
      requireVar(hull, ALOAD, 0, "ship");
      code.insertBefore(site, new VarInsnNode(ALOAD, 1));
      code.insertBefore(site, new LdcInsnNode(ORIGINAL));
      site.owner = INDEX;
      site.name = "find";
      site.desc = FIND;
    }
    return copy;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    int index = plan.pass.install();
    plan.pass.body().instructions.insertBefore(plan.site, new VarInsnNode(ALOAD, index));
    plan.site.name = HELPER;
    plan.site.desc = COPY;
    plan.pass.owner().methods.add(plan.copy);
    var report = new PatchReport();
    report.add("local ship variant lookup", 3);
    return report;
  }

  private void lookupContract() {
    try (var in = loader.getResourceAsStream(MISC + ".class")) {
      if (in == null) throw mismatch("missing AshMisc");
      var node = readClass(in.readAllBytes());
      var m = requireMethod(node, "getVaraint", LOOKUP);
      if (!MISC.equals(node.name) || m.access != (ACC_PUBLIC | ACC_STATIC) || !m.tryCatchBlocks.isEmpty())
        throw mismatch("AshMisc lookup");
      var c = new LoaderCursor("AshMisc.getVaraint", firstExecutable(m));
      c.take(ACONST_NULL);
      c.local(ASTORE, 1);
      var first = variants(c, 2);
      var end = c.target(IFEQ);
      c.element(2, "java/lang/String", 3);
      c.call(INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";");
      c.local(ALOAD, 3);
      c.call(INVOKEINTERFACE, SETTINGS, "getVariant", "(" + STRING + ")L" + VARIANT + ";");
      c.local(ASTORE, 4);
      c.local(ALOAD, 4);
      c.call(INVOKEINTERFACE, VARIANT, "getVariantFilePath", "()" + STRING);
      var file = c.target(IFNONNULL);
      c.edge(GOTO, first);
      c.at(file);
      c.local(ALOAD, 4);
      c.call(INVOKEINTERFACE, VARIANT, "getHullSpec", "()L" + HULL + ";");
      c.call(INVOKEINTERFACE, HULL, "getHullId", "()" + STRING);
      c.local(ALOAD, 0);
      c.call(INVOKEINTERFACE, HULL, "getHullId", "()" + STRING);
      c.call(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z");
      var more = c.target(IFEQ);
      c.local(ALOAD, 3);
      c.local(ASTORE, 1);
      c.edge(GOTO, end);
      c.at(more);
      c.edge(GOTO, first);
      c.at(end);
      c.local(ALOAD, 1);
      var done = c.target(IFNONNULL);
      c.local(ALOAD, 0);
      c.call(INVOKEINTERFACE, HULL, "getHullId", "()" + STRING);
      var concat = (InvokeDynamicInsnNode) c.take(INVOKEDYNAMIC);
      if (!concat.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")
          || !concat.bsm.getName().equals("makeConcatWithConstants") || !concat.desc.equals("(" + STRING + ")" + STRING)
          || concat.bsmArgs.length != 1 || !"\u0001_Hull".equals(concat.bsmArgs[0]))
        throw mismatch("hull suffix");
      c.local(ASTORE, 2);
      var second = variants(c, 3);
      c.edge(IFEQ, done);
      c.element(3, "java/lang/String", 4);
      c.local(ALOAD, 2);
      c.local(ALOAD, 4);
      c.call(INVOKEVIRTUAL, "java/lang/String", "equalsIgnoreCase", "(" + STRING + ")Z");
      var next = c.target(IFEQ);
      c.local(ALOAD, 4);
      c.local(ASTORE, 1);
      c.edge(GOTO, done);
      c.at(next);
      c.edge(GOTO, second);
      c.at(done);
      c.local(ALOAD, 1);
      c.take(ARETURN);
      if (c.next != null) throw mismatch("unexpected lookup tail");
    } catch (IOException unavailable) {
      throw mismatch("cannot read AshMisc");
    }
  }

  private static AbstractInsnNode variants(LoaderCursor c, int slot) {
    c.call(INVOKESTATIC, API + "Global", "getSettings", "()L" + SETTINGS + ";");
    c.call(INVOKEINTERFACE, SETTINGS, "getAllVariantIds", "()Ljava/util/List;");
    c.call(INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;");
    c.local(ASTORE, slot);
    var test = c.local(ALOAD, slot);
    c.call(INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z");
    return test;
  }
}
