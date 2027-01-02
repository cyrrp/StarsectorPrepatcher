package com.starsector.prepatcher.agent.aotd;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import com.starsector.prepatcher.agent.uieconomy.ReadOnlyUiEconomyStepTransformer;
import java.security.ProtectionDomain;
import java.util.List;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.readClass;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.hasPatchMarker;
import static com.starsector.prepatcher.agent.bytecode.OwnedTemplates.templateBody;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

/** Share only a proof of absence of a later veto, within one synchronous eligibility loop. */
public final class TradeCollector implements StructuredPatch<TradeCollector.Plan> {
  public static final String KEY = TradeDemand.KEY;
  public static final String TARGET = "ashlib/data/plugins/events/AshlibBaseEventManager";
  static final String EVENT = "ashlib/data/plugins/events/AshlibBaseEvent";
  private static final String PASS = "com/fs/starfarer/api/StarsectorPrepatcherTradeDemand$Pass";
  private static final String IT = "java/util/Iterator", ITER = "L" + IT + ";";
  private static final String ASK = "(L" + EVENT + ";" + ITER + "L" + TARGET + ";)Z";
  private static final String CHOICE = "canEvenFireEvent", BRIDGE = "spp$ask";
  private static final String WRAP = "(" + ITER + ")" + ITER;

  private static ClassNode read(ClassLoader loader, String name) throws Exception {
    try (var stream = loader.getResourceAsStream(name + ".class")) {
      if (stream == null) throw mismatch(KEY + " missing class");
      ClassNode node = readClass(stream.readAllBytes());
      if (!name.equals(node.name)) throw mismatch(KEY + " class");
      return node;
    }
  }

  private static void getter(MethodNode m) {
    if ((m.access & (ACC_NATIVE | ACC_ABSTRACT)) != 0 || !m.tryCatchBlocks.isEmpty()) throw mismatch(KEY);
    for (var op : m.instructions) {
      int code = op.getOpcode();
      if (op instanceof MethodInsnNode || op instanceof InvokeDynamicInsnNode
          || code == PUTFIELD || code == PUTSTATIC || code >= IASTORE && code <= SASTORE)
        throw mismatch(KEY + " callback in " + m.name);
    }
  }

  // Check all actual implementations of the manager's intermediate predicates. An
  // overriding mod still receives its original callback and cannot claim the pass.
  public static boolean visible(ClassLoader loader, ClassLoader runtime, ProtectionDomain domain, byte[] bytes) {
    if (loader == null || !ReadOnlyUiEconomyStepTransformer.isSameOrChildLoader(loader, runtime)) return false;
    try {
      if (Class.forName(PASS.replace('/', '.'), false, loader).getClassLoader() != runtime) return false;
      var event = AoTDForkClassOwnership.ownedClass(loader, domain, EVENT);
      var manager = readClass(bytes);
      getter(requireMethod(manager, "getEvents", "()Ljava/util/LinkedHashMap;"));
      // AshLib lives in a separate archive. Its presence alone does not imply the AoTD fork.
      String entry = TradeDemand.TARGET + ".class";
      var resource = loader.getResource(entry);
      if (resource == null) return false;
      var connection = resource.openConnection();
      connection.setUseCaches(false);
      var origin = connection instanceof java.net.JarURLConnection jar ? jar.getJarFileURL()
          : resource.toURI().resolve("../".repeat(TradeDemand.TARGET.split("/").length - 1)).toURL();
      if (!AoTDForkClassOwnership.matchesOrigin(loader, origin)) return false;
      var trade = read(loader, TradeDemand.TARGET);
      var base = read(loader, trade.superName);
      var other = read(loader, TradeDemand.OTHER);
      if (!base.superName.equals(EVENT) || !other.superName.equals(trade.name)
          || !methods(other, CHOICE, "()Z").isEmpty()) return false;
      for (var call : calls(loop(manager), INVOKEVIRTUAL, EVENT, null, null)) {
        if (call.name.equals(CHOICE)) continue;
        getter(requireMethod(event, call.name, call.desc));
        for (var type : List.of(base, trade, other))
          for (var method : methods(type, call.name, call.desc)) getter(method);
      }
      getter(requireMethod(other, "getPercentages", "()[I"));
      checkChoice(trade, false);
      return true;
    } catch (Exception | LinkageError unknown) {
      return false;
    }
  }

  // Check again on the event as actually defined, in case another transformer
  // has inserted work before its candidate lookup.
  static void checkChoice(ClassNode trade, boolean patched) {
    getter(requireMethod(trade, "getPercentages", "()[I"));
    var check = requireMethod(trade, CHOICE, "()Z");
    only(calls(check, INVOKEVIRTUAL, trade.name, "getPercentages", "()[I"), KEY);
    only(calls(check, INVOKESTATIC, "java/lang/Math", "max", "(II)I"), KEY);
    if (countMethodInstructions(check) != (patched ? 5 : 4) || countOpcode(check, INVOKEDYNAMIC) != 0
        || countOpcode(check, PUTSTATIC) != 0 || countOpcode(check, PUTFIELD) != 0) throw mismatch(KEY);
  }

  record Plan(ClassNode owner, MethodNode loop, MethodInsnNode iterator, int slot,
      MethodInsnNode query, MethodNode bridge) {}

  @Override public Match<Plan> match(ClassNode node) {
    boolean patched = hasPatchMarker(node, KEY);
    var plan = inspect(node, patched);
    return patched ? Match.alreadyApplied(KEY) : Match.plan(plan);
  }

  private static MethodNode loop(ClassNode node) {
    return requireMethod(node, "collectValidEvents", "(Ljava/lang/Boolean;Ljava/lang/String;)Ljava/util/List;");
  }

  private static Plan inspect(ClassNode owner, boolean patched) {
    var m = loop(owner);
    if ((m.access & (ACC_STATIC | ACC_PRIVATE)) != ACC_PRIVATE) throw mismatch(KEY + " visibility");
    if (!TARGET.equals(owner.name)
        || (requireField(owner, "events", "Ljava/util/LinkedHashMap;").access & ACC_STATIC) != 0
        || (requireField(owner, "requestedImmediateEvents", "Ljava/util/LinkedHashSet;").access & ACC_STATIC) != 0)
      throw mismatch(KEY + " manager");
    var iter = only(calls(m, INVOKEVIRTUAL, "java/util/ArrayList", "iterator", "()" + ITER), KEY);
    var wrap = nextMeaningful(iter);
    var store = requireVar(patched ? nextMeaningful(wrap) : wrap, ASTORE, KEY);
    int slot = store.var;
    var check = only(calls(m, INVOKEINTERFACE, IT, "hasNext", "()Z"), KEY);
    var next = only(calls(m, INVOKEINTERFACE, IT, "next", "()Ljava/lang/Object;"), KEY);
    var add = only(calls(m, INVOKEINTERFACE, "java/util/List", "add", "(Ljava/lang/Object;)Z"), KEY);
    only(calls(m, INVOKESPECIAL, "java/util/ArrayList", "<init>", "()V"), KEY);
    requireCall(asMethod(previousMeaningful(iter), KEY), INVOKESPECIAL, "java/util/ArrayList",
        "<init>", "(Ljava/util/Collection;)V", KEY);
    var query = patched ? only(calls(m, INVOKESTATIC, TARGET, BRIDGE, ASK), KEY)
        : only(calls(m, INVOKEVIRTUAL, EVENT, CHOICE, "()Z"), KEY);
    if (requireVar(previousMeaningful(next), ALOAD, KEY).var != slot
        || requireVar(previousMeaningful(check), ALOAD, KEY).var != slot) throw mismatch(KEY);
    var bridge = requireMethod(TradeDemand.template(), "collectQuery", ASK);
    bridge.name = BRIDGE;
    bridge.access = ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC;
    requireCount(KEY + " wrapper", countCalls(m, -1, PASS, null, null), patched ? 1 : 0);
    requireCount(KEY + " bridge", methods(owner, BRIDGE, ASK).size(), patched ? 1 : 0);
    if (patched) {
      requireCall(asMethod(wrap, KEY), INVOKESTATIC, PASS, "wrap", WRAP, KEY);
      var body = requireMethod(owner, BRIDGE, ASK);
      var self = requireVar(previousMeaningful(query), ALOAD, KEY);
      if (self.var != 0 || requireVar(previousMeaningful(self), ALOAD, KEY).var != slot
          || body.access != bridge.access || !templateBody(body).equals(templateBody(bridge))) throw mismatch(KEY);
    }
    // A successful iteration appends to the private list and goes straight back
    // to hasNext. No foreign work may intervene before the next predicate.
    var back = requireJump(nextMeaningful(nextMeaningful(add)), GOTO, KEY);
    var latch = requireJump(nextMeaningful(back.label), GOTO, KEY);
    if (nextMeaningful(latch.label) != previousMeaningful(check)) throw mismatch(KEY + " iterator latch");
    for (var op = store.getNext(); op != back; op = op.getNext()) {
      if (op instanceof VarInsnNode v && v.getOpcode() == ASTORE && (v.var == slot || v.var == 0))
        throw mismatch(KEY + " changed manager or iterator");
      if (op == null || op instanceof InvokeDynamicInsnNode || op.getOpcode() == PUTFIELD
          || op.getOpcode() == PUTSTATIC) throw mismatch(KEY);
      if (op instanceof MethodInsnNode c && c != check && c != next && c != query && c != add
          && !callMatches(c, INVOKEVIRTUAL, EVENT, null, null)
          && !callMatches(c, INVOKEVIRTUAL, "java/lang/Boolean", "booleanValue", "()Z")
          && !callMatches(c, INVOKEVIRTUAL, "java/util/LinkedHashSet", "contains", "(Ljava/lang/Object;)Z")
          && !callMatches(c, INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z"))
        throw mismatch(KEY + " unexpected callback");
    }
    return new Plan(owner, m, iter, slot, query, bridge);
  }

  @Override public PatchReport mutate(Plan p) {
    var code = p.loop.instructions;
    code.insert(p.iterator, new MethodInsnNode(INVOKESTATIC, PASS, "wrap", WRAP, false));
    code.insertBefore(p.query, new VarInsnNode(ALOAD, p.slot));
    code.insertBefore(p.query, new VarInsnNode(ALOAD, 0));
    code.set(p.query, new MethodInsnNode(INVOKESTATIC, TARGET, BRIDGE, ASK, false));
    p.owner.methods.add(p.bridge);
    var report = new PatchReport();
    report.add("scoped availability loop", 1);
    return report;
  }

  @Override public void verify(Plan p, ClassNode node) { inspect(node, true); }
}
