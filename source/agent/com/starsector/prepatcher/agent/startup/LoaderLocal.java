package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Mutations.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import org.objectweb.asm.tree.*;

/** One fresh index per loader invocation, including recursive loads and reloads. */
record LoaderLocal(ClassNode owner, int position, MethodNode body, String type) {
  static LoaderLocal expand(ClassNode owner, MethodNode original, String type) {
    var expanded = readClassExpanded(writeClass(owner));
    var body = requireMethod(expanded, original.name, original.desc);
    return new LoaderLocal(owner, owner.methods.indexOf(original), body, type);
  }

  // Keep the public method intact. Only the indexed loop calls this copy.
  // Both source signatures are static void with one-slot arguments.
  static MethodNode withIndex(MethodNode source, String helper, String index, int slot) {
    if (source.access != (ACC_PUBLIC | ACC_STATIC) || source.signature != null
        || source.visibleLocalVariableAnnotations != null || source.invisibleLocalVariableAnnotations != null)
      throw mismatch("unsupported loader helper metadata for " + source.name);
    String desc = source.desc.substring(0, source.desc.length() - 2) + "L" + index + ";)V";
    var copy = new MethodNode(ACC_PRIVATE | ACC_STATIC | ACC_SYNTHETIC, helper, desc, null,
        source.exceptions.toArray(String[]::new));
    source.accept(copy);
    // Include the unannotated index in both parameter annotation tables.
    if (copy.visibleParameterAnnotations != null) copy.visibleAnnotableParameterCount = slot + 1;
    if (copy.invisibleParameterAnnotations != null) copy.invisibleAnnotableParameterCount = slot + 1;
    if (copy.parameters != null) copy.visitParameter(null, ACC_SYNTHETIC);
    for (var n : copy.instructions) {
      if (n instanceof VarInsnNode v && v.var >= slot) v.var++;
      else if (n instanceof IincInsnNode inc && inc.var >= slot) inc.var++;
      else if (n instanceof FrameNode frame) {
        if (frame.type != F_NEW || frame.local.size() < slot) throw mismatch("argument frame in " + source.name);
        frame.local.add(slot, index);
      }
    }
    if (copy.localVariables != null) for (var v : copy.localVariables) if (v.index >= slot) v.index++;
    copy.maxLocals++;
    return copy;
  }

  int install() {
    int local = body.maxLocals++;
    appendInitializedLocalToExpandedFrames(body, local, type);
    var init = new InsnList();
    init.add(new TypeInsnNode(NEW, type));
    init.add(new InsnNode(DUP));
    init.add(new MethodInsnNode(INVOKESPECIAL, type, "<init>", "()V", false));
    init.add(new VarInsnNode(ASTORE, local));
    body.instructions.insert(init);
    owner.methods.set(position, body);
    return local;
  }

  private boolean initialized(FrameNode frame, int slot) {
    if (frame.type != F_NEW || frame.local == null) return false;
    for (Object value : frame.local) {
      if (slot == 0) return type.equals(value);
      slot -= LONG.equals(value) || DOUBLE.equals(value) ? 2 : 1;
    }
    return false;
  }

  int verify(int reads) {
    var allocation = firstExecutable(body);
    if (countNew(body, type) != 1 || !(allocation instanceof TypeInsnNode n) || !type.equals(n.desc)
        || n.getOpcode() != NEW || nextMeaningful(n).getOpcode() != DUP)
      throw mismatch("expected one loader-local " + type + " at method entry");
    var constructor = asMethod(nextMeaningful(nextMeaningful(n)), type);
    requireCall(constructor, INVOKESPECIAL, type, "<init>", "()V", type);
    var store = requireVar(nextMeaningful(constructor), ASTORE, type);
    if (hasExternalControlFlowEntry(body, allocation, store)) throw mismatch("entry into " + type + " initializer");
    int loads = 0;
    for (var insn : body.instructions) {
      if (insn instanceof MethodInsnNode call && call.itf && type.equals(call.owner))
        throw mismatch("loader index invoked as an interface");
      if (insn instanceof FrameNode frame && !initialized(frame, store.var))
        throw mismatch("missing loader index " + type + " in stack map");
      if (insn instanceof VarInsnNode v && v.var == store.var && v != store) {
        if (v.getOpcode() != ALOAD) throw mismatch("loader index overwritten");
        loads++;
      } else if (insn instanceof IincInsnNode inc && inc.var == store.var) throw mismatch("loader index incremented");
    }
    requireCount("loader index uses", loads, reads);
    return store.var;
  }
}
