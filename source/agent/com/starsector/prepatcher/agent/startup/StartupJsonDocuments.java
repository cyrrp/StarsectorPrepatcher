package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Flow.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.Match;
import com.starsector.prepatcher.agent.patch.PatchReport;
import com.starsector.prepatcher.agent.patch.StructuredPatch;
import java.util.function.Predicate;
import org.objectweb.asm.tree.*;

/** Reuse only the pure text-to-object step, before a layer can be changed by a merge or a caller. */
public final class StartupJsonDocuments implements StructuredPatch<StartupJsonDocuments.Plan> {
  public static final String ID = "startupJsonDocuments";
  static final String HOOK = "com/fs/starfarer/api/StarsectorPrepatcherDocuments";
  private static final String JSON = "org/json/JSONObject";
  private static final String BUFFER = "java/lang/StringBuffer";
  private static final String STRING = "Ljava/lang/String;";
  private static final String LOOKUP = "(" + STRING + ")L" + JSON + ";";
  private static final String PARSE = "(" + STRING + STRING + ")L" + JSON + ";";

  record Plan(MethodNode method, AbstractInsnNode entry, AbstractInsnNode allocation, MethodInsnNode constructor) {
  }

  static int documentCalls(ClassNode node) {
    int count = 0;
    for (var method : node.methods) {
      for (var insn : method.instructions) {
        if (insn instanceof MethodInsnNode call && HOOK.equals(call.owner)) {
          if (call.itf || call.getOpcode() != INVOKESTATIC) throw mismatch("expected static document helper");
          count++;
        }
      }
    }
    return count;
  }

  // The lexical scan is sufficient only if no edge can detour into unchecked code
  // or re-enter the prologue. Exempt only the separately checked miss and outer handler.
  static void requireBodyEdges(MethodNode method, AbstractInsnNode first, AbstractInsnNode last,
      JumpInsnNode miss, TryCatchBlockNode outer) {
    var code = method.instructions;
    int from = code.indexOf(first), to = code.indexOf(last);
    Predicate<AbstractInsnNode> outside = n -> n == null || code.indexOf(n) < from || code.indexOf(n) > to;
    Predicate<LabelNode> escapes = label -> outside.test(nextMeaningful(label));
    for (var n : code) {
      if (n == miss) continue;
      if (n instanceof JumpInsnNode jump && (outside.test(n) || escapes.test(jump.label))
          || n instanceof TableSwitchInsnNode table
              && (outside.test(n) || escapes.test(table.dflt) || table.labels.stream().anyMatch(escapes))
          || n instanceof LookupSwitchInsnNode lookup
              && (outside.test(n) || escapes.test(lookup.dflt) || lookup.labels.stream().anyMatch(escapes)))
        throw mismatch("unexpected branch across the startup boundary");
    }
    for (var block : method.tryCatchBlocks) {
      if (block != outer && (escapes.test(block.start) || escapes.test(block.end) || escapes.test(block.handler)))
        throw mismatch("unexpected exception handler across the startup boundary");
    }
  }

  static void requireStackValue(LabelNode label, String type) {
    for (var n = label.getNext(); n != null && n.getOpcode() < 0; n = n.getNext()) {
      if (n instanceof FrameNode frame && frame.stack != null && frame.stack.size() == 1
          && type.equals(frame.stack.get(0)))
        return;
    }
    throw mismatch("expected a stack map with " + type);
  }

  @Override
  public Match<Plan> match(ClassNode node) {
    MethodNode method = requireMethod(node, "Ö00000", PARSE);
    var error = only(method.tryCatchBlocks, "JSON error context");
    var entry = firstExecutable(method);
    if ((method.access & ACC_STATIC) == 0 || !"org/json/JSONException".equals(error.type) || entry == null
        || nextMeaningful(error.start) != entry)
      throw mismatch("expected a static parser with a path-aware JSON exception handler");
    int hooks = documentCalls(node);
    boolean patched = hooks != 0;
    if (patched && hooks != 2) throw mismatch("incomplete document hooks");
    var frames = sourceFrames(node.name, method);
    var first = entry;
    JumpInsnNode branch = null;
    if (patched) {
      var lookup = only(calls(method, INVOKESTATIC, HOOK, "lookup", LOOKUP), "document lookup");
      var dup = nextMeaningful(lookup);
      branch = requireJump(nextMeaningful(dup), IFNULL, "document miss");
      requireStackValue(branch.label, JSON);
      var hit = nextMeaningful(branch);
      var miss = nextMeaningful(branch.label);
      if (nextMeaningful(entry) != lookup || !sourceIsLocal(argumentSource(method, lookup, frames, 0), ALOAD, 1)
          || dup.getOpcode() != DUP || hit == null || hit.getOpcode() != ARETURN || miss == null
          || nextMeaningful(hit) != miss || miss.getOpcode() != POP)
        throw mismatch("expected an early return only for a document hit");
      first = nextMeaningful(miss);
    }

    var text = only(calls(method, INVOKEVIRTUAL, BUFFER, "toString", "()" + STRING), "normalized JSON text");
    var factory = asMethod(nextMeaningful(text), "JSON construction");
    var buffer = previousMeaningful(text);
    var start = previousMeaningful(buffer);
    if (!(first instanceof TypeInsnNode init) || first.getOpcode() != NEW || !BUFFER.equals(init.desc)
        || !sourceIsLocal(receiverSource(method, text, frames), ALOAD, 2)
        || !sourceContains(argumentSource(method, factory, frames, patched ? 1 : 0), text))
      throw mismatch("JSON text must come from the local normalization buffer");
    if (patched) {
      requireCall(factory, INVOKESTATIC, HOOK, "parse", PARSE, "document parse");
      requireVar(start, ALOAD, 1, "original JSON source");
      if (!sourceIsLocal(argumentSource(method, factory, frames, 0), ALOAD, 1) || countNew(method, JSON) != 0)
        throw mismatch("document parse must receive the original source");
    } else {
      requireCall(factory, INVOKESPECIAL, JSON, "<init>", "(" + STRING + ")V", "JSON constructor");
      if (start == null || start.getOpcode() != DUP || !(previousMeaningful(start) instanceof TypeInsnNode allocation)
          || allocation.getOpcode() != NEW || !JSON.equals(allocation.desc) || countNew(method, JSON) != 1
          || !sourceContains(receiverSource(method, factory, frames), start))
        throw mismatch("expected a single new JSONObject from the normalized text");
      start = allocation;
      requireNoStackMapFrame(allocation, factory, "JSON construction");
    }

    // Nothing observable and no path or external state may participate on the skipped path.
    int reads = 0, writes = 0;
    for (var n = first; n != start; n = nextMeaningful(n)) {
      if (n == null) throw mismatch("missing JSON construction after normalization");
      if (n instanceof MethodInsnNode call) {
        if (callMatches(call, INVOKESPECIAL, BUFFER, "<init>", "()V")
            && previousMeaningful(previousMeaningful(n)) == first)
          continue;
        if (callMatches(call, INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C")
            || callMatches(call, INVOKEVIRTUAL, "java/lang/String", "length", "()I")) {
          if (!sourceIsLocal(receiverSource(method, call, frames), ALOAD, 1)) throw mismatch("foreign text source");
          reads++;
        } else if (callMatches(call, INVOKEVIRTUAL, BUFFER, "append", "(C)Ljava/lang/StringBuffer;")
            && sourceIsLocal(receiverSource(method, call, frames), ALOAD, 2)) {
              writes++;
            } else
          throw mismatch("unexpected call in JSON normalization");
      } else if (n instanceof VarInsnNode var && (var.var == 0 || var.var == 1 && var.getOpcode() != ALOAD)
          || n instanceof FieldInsnNode || n instanceof InvokeDynamicInsnNode || n instanceof TypeInsnNode && n != first
          || n instanceof LdcInsnNode || isReturnOpcode(n.getOpcode())) {
            throw mismatch("unexpected input or exit in JSON normalization");
          }
    }
    var store = requireVar(nextMeaningful(factory), ASTORE, "parsed object");
    var load = nextMeaningful(store);
    requireVar(load, ALOAD, store.var, "returned object");
    var exit = nextMeaningful(load);
    if (reads != 2 || writes != 2 || containsWriteOrMonitor(method) || exit == null || exit.getOpcode() != ARETURN
        || nextMeaningful(error.end) != exit || countReturnOpcodes(method) != (patched ? 2 : 1)
        || previousMeaningful(error.handler) != exit)
      throw mismatch("expected the parser to return the new object directly");
    requireBodyEdges(method, first, start, branch, error);
    return patched ? Match.alreadyApplied("verified document lookup, parse and return")
        : Match.plan(new Plan(method, entry, start, factory));
  }

  @Override
  public PatchReport mutate(Plan plan) {
    var code = plan.method.instructions;
    LabelNode miss = new LabelNode();
    var lookup = new InsnList();
    lookup.add(new VarInsnNode(ALOAD, 1));
    lookup.add(new MethodInsnNode(INVOKESTATIC, HOOK, "lookup", LOOKUP, false));
    lookup.add(new InsnNode(DUP));
    lookup.add(new JumpInsnNode(IFNULL, miss));
    lookup.add(new InsnNode(ARETURN));
    lookup.add(miss);
    lookup.add(new FrameNode(F_SAME1, 0, null, 1, new Object[]{JSON}));
    lookup.add(new InsnNode(POP));
    code.insertBefore(plan.entry, lookup);
    code.remove(nextMeaningful(plan.allocation)); // DUP
    code.set(plan.allocation, new VarInsnNode(ALOAD, 1));
    code.set(plan.constructor, new MethodInsnNode(INVOKESTATIC, HOOK, "parse", PARSE, false));
    PatchReport report = new PatchReport();
    report.add("startup JSON documents", 1);
    return report;
  }
}
