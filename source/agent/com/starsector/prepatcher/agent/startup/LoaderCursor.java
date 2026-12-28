package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import org.objectweb.asm.tree.*;

final class LoaderCursor {
  private static final String LIST = "java/util/List", ITER = "java/util/Iterator";
  private static final String ADD = "(Ljava/lang/Object;)Z";
  private final String label;
  AbstractInsnNode next;
  LoaderCursor(String label, AbstractInsnNode first) {
    this.label = label;
    next = first;
  }
  AbstractInsnNode take(int op) {
    var n = next;
    if (n == null || n.getOpcode() != op) throw mismatch(label + " expected opcode " + op);
    next = nextMeaningful(n);
    return n;
  }
  AbstractInsnNode local(int op, int slot) {
    var n = take(op);
    requireVar(n, op, slot, label);
    return n;
  }
  MethodInsnNode call(int op, String owner, String name, String desc) {
    var m = asMethod(take(op), label);
    requireCall(m, op, owner, name, desc, label);
    if (m.itf != (op == INVOKEINTERFACE)) throw mismatch(name + " call kind");
    return m;
  }
  void at(AbstractInsnNode n) {
    if (next != n) throw mismatch(label + " join");
  }
  AbstractInsnNode target(int op) {
    return nextMeaningful(requireJump(take(op), op, label).label);
  }
  void edge(int op, AbstractInsnNode dest) {
    if (target(op) != dest) throw mismatch(label + " branch");
  }
  void type(int op, String type) {
    if (!(take(op) instanceof TypeInsnNode n) || !type.equals(n.desc)) throw mismatch(label + " type");
  }
  void create(String type) {
    type(NEW, type);
    take(DUP);
    call(INVOKESPECIAL, type, "<init>", "()V");
  }
  AbstractInsnNode iterator(String owner, int from, int to) {
    local(ALOAD, from);
    call(INVOKEINTERFACE, owner, "iterator", "()Ljava/util/Iterator;");
    return local(ASTORE, to);
  }
  void element(int from, String type, int to) {
    local(ALOAD, from);
    call(INVOKEINTERFACE, ITER, "next", "()Ljava/lang/Object;");
    type(CHECKCAST, type);
    local(ASTORE, to);
  }
  AbstractInsnNode more(int iter, AbstractInsnNode dest) {
    local(ALOAD, iter);
    call(INVOKEINTERFACE, ITER, "hasNext", "()Z");
    var branch = next;
    edge(IFNE, dest);
    return branch;
  }
  void add() {
    call(INVOKEINTERFACE, LIST, "add", ADD);
    take(POP);
  }
}
