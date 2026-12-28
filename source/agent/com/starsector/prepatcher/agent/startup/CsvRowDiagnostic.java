package com.starsector.prepatcher.agent.startup;

import com.starsector.prepatcher.agent.patch.*;
import org.objectweb.asm.tree.*;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Names.HOOKS;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

public final class CsvRowDiagnostic implements StructuredPatch<CsvRowDiagnostic.Plan> {
  private static final String ARRAY = "org/json/JSONArray", ROW = "org/json/JSONObject", L = "CSV last row";
  private static final String SB = "java/lang/StringBuilder", APPEND = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";
  private static final String LAST = "csvLastRow", DESC = "(Lorg/json/JSONArray;)Ljava/lang/String;";
  private static final String MARK = "], last added row:\n";
  private static final String LOAD = "(Ljava/lang/String;)Lorg/json/JSONArray;";
  private static final String FR_PARSE = "(Ljava/lang/String;Z)Lcom/genir/renderer/overrides/loading/CSVLoader$CSVData;";
  private static final String FR_ROW = "(Ljava/util/List;Ljava/util/List;)Lorg/json/JSONObject;";
  record Plan(MethodNode method, AbstractInsnNode eager, AbstractInsnNode use) {}

  @Override public Match<Plan> match(ClassNode node) {
    var parser = optionalMethod(node, "parseCSV", FR_PARSE);
    if (parser != null) return fastRendering(node, parser);
    var m = only(node.methods.stream().filter(x -> x.desc.equals(LOAD)
        && (x.access & ACC_STATIC) != 0 && countStringConstants(x, MARK) != 0).toList(), L);
    var code = meaningfulInstructions(m);
    var c = new LoaderCursor(L, code.get(0));
    c.create(ARRAY);
    var array = c.local(ASTORE, 1);
    var init = only(code.stream().filter(n -> n instanceof VarInsnNode v && v.var == 10
        && v.getOpcode() == ASTORE && previousMeaningful(v).getOpcode() == ACONST_NULL).toList(), L);
    var row = only(code.stream().filter(n -> n instanceof TypeInsnNode t && t.getOpcode() == NEW && t.desc.equals(ROW)).toList(), L);
    var state = only(code.stream().takeWhile(n -> n != row).filter(n -> n.getOpcode() == GETSTATIC
        && nextMeaningful(n).getOpcode() == IF_ACMPNE).map(FieldInsnNode.class::cast).toList(), L);
    requireVar(previousMeaningful(state), ALOAD, 13, L);
    for (var n = previousMeaningful(state).getNext(); n != nextMeaningful(state); n = n.getNext())
      if (n instanceof LabelNode || n instanceof FrameNode) throw mismatch(L + " state edge");
    c = new LoaderCursor(L, row);
    c.create(ROW);
    var create = c.local(ASTORE, 6);
    var cell = only(calls(m, INVOKEVIRTUAL, ROW, "put", "(Ljava/lang/String;Ljava/lang/Object;)Lorg/json/JSONObject;"), L);
    if (code.indexOf(init) >= code.indexOf(row) || code.indexOf(cell) < code.indexOf(row) + 7) throw mismatch(L);
    c = new LoaderCursor(L, code.get(code.indexOf(cell) - 7));
    var write = c.local(ALOAD, 6);
    c.local(ALOAD, 2);
    c.local(ILOAD, 8);
    c.call(INVOKEINTERFACE, "java/util/List", "get", "(I)Ljava/lang/Object;");
    c.type(CHECKCAST, "java/lang/String");
    c.local(ALOAD, 7);
    c.call(INVOKEVIRTUAL, "java/lang/StringBuffer", "toString", "()Ljava/lang/String;");
    requireNoControlBoundary(write, cell, L);
    if (nextMeaningful(cell).getOpcode() != POP) throw mismatch(L);
    var put = only(calls(m, INVOKEVIRTUAL, ARRAY, "put", "(Ljava/lang/Object;)Lorg/json/JSONArray;"), L);
    c = new LoaderCursor(L, previousMeaningful(previousMeaningful(put)));
    var receiver = c.local(ALOAD, 1);
    var added = c.local(ALOAD, 6);
    c.call(INVOKEVIRTUAL, ARRAY, "put", "(Ljava/lang/Object;)Lorg/json/JSONArray;");
    c.take(POP);
    boolean post = countCalls(m, -1, HOOKS, LAST, DESC) != 0;
    AbstractInsnNode eager = null, save = null;
    if (!post) {
      eager = c.local(ALOAD, 6);
      c.take(ICONST_2);
      var format = c.call(INVOKEVIRTUAL, ROW, "toString", "(I)Ljava/lang/String;");
      if (format.visibleTypeAnnotations != null || format.invisibleTypeAnnotations != null) throw mismatch(L);
      save = c.local(ASTORE, 10);
      requireNoControlBoundary(receiver, save, L);
    }
    requireField(c.take(GETSTATIC), GETSTATIC, state.owner, state.name, state.desc, L);
    c.local(ASTORE, 13);
    if (!(c.target(GOTO) instanceof IincInsnNode inc) || inc.var != 15 || inc.incr != 1) throw mismatch(L);
    requireFreshRow(m, inc, nextMeaningful(state), create);
    var mark = only(code.stream().filter(n -> isStringLdc(n, MARK)).toList(), L);
    c = new LoaderCursor(L, mark);
    c.take(LDC);
    c.call(INVOKEVIRTUAL, SB, "append", APPEND);
    var use = c.local(ALOAD, post ? 1 : 10);
    if (post) c.call(INVOKESTATIC, HOOKS, LAST, DESC);
    c.call(INVOKEVIRTUAL, SB, "append", APPEND);
    c.call(INVOKEVIRTUAL, SB, "toString", "()Ljava/lang/String;");
    c.call(INVOKESPECIAL, "org/json/JSONException", "<init>", "(Ljava/lang/String;)V");
    requireNoControlBoundary(mark, c.take(ATHROW), L);
    requireCount(L, countCalls(m, -1, HOOKS, LAST, DESC), post ? 1 : 0);
    requireCount(L, countCalls(m, -1, ROW, "toString", "(I)Ljava/lang/String;"), post ? 0 : 1);
    // The header reuses slot 6. Only a fresh string-valued row can reach the array after initialization.
    boolean body = false;
    for (var n : code) {
      if (n == init) body = true;
      if (!(n instanceof VarInsnNode v) || n == use) continue;
      if (v.var == 1 && n != array && n != receiver && !(v.getOpcode() == ALOAD && nextMeaningful(v).getOpcode() == ARETURN)
          || v.var == 6 && body && n != create && n != write && n != added && n != eager
          || v.var == 10 && n != init && n != save) throw mismatch(L + " unexpected local use");
    }
    return post ? Match.alreadyApplied(L) : Match.plan(new Plan(m, eager, use));
  }

  // FR builds rows from lists. Its only pretty-print must feed the error directly.
  private static Match<Plan> fastRendering(ClassNode node, MethodNode parser) {
    var load = only(node.methods.stream().filter(m -> m.desc.equals(LOAD) && (m.access & ACC_STATIC) != 0).toList(), L);
    var c = new LoaderCursor(L, meaningfulInstructions(load).get(0));
    c.local(ALOAD, 0);
    c.take(ICONST_1);
    c.call(INVOKESTATIC, node.name, "parseCSV", FR_PARSE);
    var row = requireMethod(node, "csvRow", FR_ROW);
    var append = only(calls(load, INVOKEVIRTUAL, ARRAY, "put", "(Ljava/lang/Object;)Lorg/json/JSONArray;"), L);
    requireCall(asMethod(previousMeaningful(append), L), INVOKESTATIC, node.name, row.name, row.desc, L);
    for (var method : java.util.List.of(load, row, parser)) {
      requireCount(L, countCalls(method, -1, ROW, "toString", "(I)Ljava/lang/String;"), method == parser ? 1 : 0);
      requireCount(L, countCalls(method, -1, HOOKS, LAST, DESC), 0);
    }
    if (!parser.tryCatchBlocks.isEmpty()) throw mismatch(L + " exception edge");
    var last = only(calls(parser, INVOKESTATIC, node.name, row.name, row.desc), L);
    c = new LoaderCursor(L, nextMeaningful(last));
    c.take(ICONST_2);
    c.call(INVOKEVIRTUAL, ROW, "toString", "(I)Ljava/lang/String;");
    var message = (InvokeDynamicInsnNode) c.take(INVOKEDYNAMIC);
    if (message.bsmArgs.length != 1 || !"\001, last added row:\n\001".equals(message.bsmArgs[0])) throw mismatch(L);
    c.call(INVOKESPECIAL, "org/json/JSONException", "<init>", "(Ljava/lang/String;)V");
    c.take(ATHROW);
    return Match.notNeeded("Fast Rendering formats the last CSV row only on a quote error");
  }

  // Once a row enters the output it must not be used again. The reset stores
  // the same enum singleton tested at the top of the next record, so the
  // IF_ACMPNE there cannot be taken until the row is replaced.
  private static void requireFreshRow(MethodNode method, AbstractInsnNode start,
      AbstractInsnNode stateTest, AbstractInsnNode fresh) {
    if (!method.tryCatchBlocks.isEmpty()) throw mismatch(L + " exception edge");
    var pending = new java.util.ArrayDeque<AbstractInsnNode>();
    var seen = new java.util.HashSet<AbstractInsnNode>();
    pending.add(start);
    while (!pending.isEmpty()) {
      var n = pending.remove();
      if (n == fresh || !seen.add(n)) continue;
      int op = n.getOpcode();
      if (n instanceof VarInsnNode v && (v.var == 6 || v.var == 13 && op != ALOAD)
          || op == PUTSTATIC || op == JSR || op == RET || op == TABLESWITCH || op == LOOKUPSWITCH)
        throw mismatch(L + " last row may change");
      if (n instanceof JumpInsnNode jump && n != stateTest)
        pending.add(nextMeaningful(jump.label));
      if (op != GOTO && op != ARETURN && op != ATHROW) pending.add(nextMeaningful(n));
    }
    if (!seen.contains(stateTest)) throw mismatch(L + " missing new record test");
  }

  @Override public PatchReport mutate(Plan plan) {
    var list = plan.method.instructions;
    var end = previousMeaningful(plan.eager);
    for (int n = 0; n < 4; n++) list.remove(nextMeaningful(end));
    ((VarInsnNode) plan.use).var = 1;
    list.insert(plan.use, new MethodInsnNode(INVOKESTATIC, HOOKS, LAST, DESC, false));
    var report = new PatchReport();
    report.add("csvRowDiagnostic", 1);
    return report;
  }

  @Override public void verify(Plan plan, ClassNode node) {
    if (!node.methods.contains(plan.method) || !match(node).alreadyApplied) throw mismatch(L);
  }
}
