package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.makeStatic;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import org.objectweb.asm.tree.*;

/** Filter only the same-trigger duplicate scan. Leave reload, parsing and both publications in Rules. */
public final class RuleIdIndex implements StructuredPatch<RuleIdIndex.Plan> {
  public static final String ID = "ruleIdIndex";
  private static final String INDEX = "com/fs/starfarer/api/StarsectorPrepatcherRuleIdIndex";
  private static final String SET = "java/util/LinkedHashSet";
  private static final String ITERATOR = "java/util/Iterator";
  private static final String LOAD = "(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V";
  private static final String LOOKUP = "(Ljava/lang/String;)L" + SET + ";";
  private static final String ITERATE = "()L" + ITERATOR + ";";
  private static final String PREVIOUS =
      "(L" + SET + ";Lcom/fs/starfarer/api/campaign/rules/RuleAPI;L" + INDEX + ";)L" + ITERATOR + ";";

  record Plan(LoaderLocal file, MethodInsnNode iterator, MethodInsnNode add, int candidate) {
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    var original = only(node.methods.stream().filter(m -> m.desc.equals(LOAD)).toList(), "rule file loader");
    if ((original.access & ACC_STATIC) == 0) throw mismatch("expected static rule file loader");
    var file = LoaderLocal.expand(node, original, INDEX);
    var m = file.body();
    var plain = calls(m, INVOKEVIRTUAL, SET, "iterator", ITERATE);
    var indexed = calls(m, INVOKESTATIC, INDEX, "previous", PREVIOUS);
    requireCount("rule bucket iteration", plain.size() + indexed.size(), 1);
    boolean patched = !indexed.isEmpty();
    var iterator = (patched ? indexed : plain).get(0);
    var add = only(calls(m, INVOKEVIRTUAL, SET, "add", "(Ljava/lang/Object;)Z"), "rule publication");
    int candidate = requireVar(previousMeaningful(add), ALOAD, "new rule").var;
    var publish = asMethod(previousMeaningful(previousMeaningful(add)), "publication lookup");
    requireCall(publish, INVOKESTATIC, node.name, publish.name, LOOKUP, "publication bucket");
    int trigger = requireVar(previousMeaningful(publish), ALOAD, "publication trigger").var;
    var source = previousMeaningful(iterator);
    if (patched) {
      int state = file.verify(2);
      requireVar(source, ALOAD, state, "rule index");
      var self = nextMeaningful(add);
      requireVar(self, ALOAD, state, "published state");
      requireCall(asMethod(nextMeaningful(self), "publication"), INVOKEVIRTUAL, INDEX, "published", "()V",
          "publication");
      source = previousMeaningful(source);
      requireVar(source, ALOAD, candidate, "indexed rule");
      source = previousMeaningful(source);
    } else if (countNew(m, INDEX) != 0) throw mismatch("partial rule index");
    requireCall(asMethod(source, "duplicate lookup"), INVOKESTATIC, node.name, publish.name, LOOKUP,
        "duplicate bucket");
    var start = previousMeaningful(source);
    requireVar(start, ALOAD, trigger, "duplicate trigger");
    if (hasExternalControlFlowEntry(m, start, add)) throw mismatch("external entry into rule check or insertion");

    // The part skipped for a new ID must contain just iteration and String equality.
    var loop = LoaderLoop.read(iterator, "duplicate rule");
    if (!loop.type().startsWith("com/fs/starfarer/campaign/rules/") || loop.value() == candidate
        || loop.value() == trigger || loop.iterator() == candidate || loop.iterator() == trigger)
      throw mismatch("expected a distinct previous rule");
    requireVar(loop.body(), ALOAD, loop.value(), "previous rule");
    var left = getter(nextMeaningful(loop.body()), loop.type());
    var right = nextMeaningful(left);
    requireVar(right, ALOAD, candidate, "new rule");
    var equals = asMethod(nextMeaningful(getter(nextMeaningful(right), loop.type())), "rule ID comparison");
    requireCall(equals, INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", "rule ID equality");
    var skip = requireJump(nextMeaningful(equals), IFEQ, "distinct IDs");
    if (nextMeaningful(skip.label) != loop.test() || previousMeaningful(loop.test()).getOpcode() != ATHROW
        || loop.exit() != previousMeaningful(publish))
      throw mismatch("rule equality must throw on duplicates and publish only after exhaustion");

    var init = only(
        calls(m, INVOKESPECIAL, loop.type(), "<init>", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
        "new rule constructor");
    var assigned = nextMeaningful(init);
    requireVar(assigned, ASTORE, candidate, "constructed rule");
    var clear = only(calls(m, INVOKEINTERFACE, "java/util/List", "clear", "()V"), "old file cleanup");
    var remove = only(calls(m, INVOKEVIRTUAL, SET, "remove", "(Ljava/lang/Object;)Z"), "old rule removal");
    var s = m.instructions;
    if (s.indexOf(remove) >= s.indexOf(clear) || s.indexOf(clear) >= s.indexOf(init)
        || s.indexOf(init) >= s.indexOf(start))
      throw mismatch("rule cleanup and load order");
    for (var n = nextMeaningful(assigned); n != start; n = nextMeaningful(n))
      if (n instanceof VarInsnNode v && v.var == candidate && v.getOpcode() != ALOAD)
        throw mismatch("constructed rule replaced before duplicate check");
    return patched ? Match.alreadyApplied("verified file-local rule ID index, comparison and publication")
        : Match.plan(new Plan(file, iterator, add, candidate));
  }

  private static MethodInsnNode getter(AbstractInsnNode n, String owner) {
    var get = asMethod(n, "rule ID");
    requireCall(get, INVOKEVIRTUAL, owner, "getId", "()Ljava/lang/String;", "rule ID");
    return get;
  }

  @Override
  public PatchReport mutate(Plan plan) {
    int index = plan.file.install();
    var code = plan.file.body().instructions;
    code.insertBefore(plan.iterator, new VarInsnNode(ALOAD, plan.candidate));
    code.insertBefore(plan.iterator, new VarInsnNode(ALOAD, index));
    makeStatic(plan.iterator, INDEX, "previous", PREVIOUS);
    var post = new InsnList();
    post.add(new VarInsnNode(ALOAD, index));
    post.add(new MethodInsnNode(INVOKEVIRTUAL, INDEX, "published", "()V", false));
    code.insert(plan.add, post);
    var report = new PatchReport();
    report.add("rule ID index", 1);
    return report;
  }
}
