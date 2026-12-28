package com.starsector.prepatcher.agent.startup;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import org.objectweb.asm.tree.*;

/** The iterator shape shared by the game's ID, tag and duplicate scans. */
record LoaderLoop(String type, int iterator, int value, AbstractInsnNode body, AbstractInsnNode test,
    AbstractInsnNode exit) {
  static LoaderLoop read(MethodInsnNode iterator, String label) {
    var store = requireVar(nextMeaningful(iterator), ASTORE, label);
    var enter = requireJump(nextMeaningful(store), GOTO, label);
    var item = nextMeaningful(enter);
    requireVar(item, ALOAD, store.var, label);
    var next = asMethod(nextMeaningful(item), label);
    requireCall(next, INVOKEINTERFACE, "java/util/Iterator", "next", "()Ljava/lang/Object;", label);
    if (!(nextMeaningful(next) instanceof TypeInsnNode cast) || cast.getOpcode() != CHECKCAST)
      throw mismatch(label + " cast");
    var value = requireVar(nextMeaningful(cast), ASTORE, label);
    var test = nextMeaningful(enter.label);
    requireVar(test, ALOAD, store.var, label);
    var more = asMethod(nextMeaningful(test), label);
    requireCall(more, INVOKEINTERFACE, "java/util/Iterator", "hasNext", "()Z", label);
    var back = requireJump(nextMeaningful(more), IFNE, label);
    if (store.var == value.var || nextMeaningful(back.label) != item) throw mismatch(label + " loop back edge");
    return new LoaderLoop(cast.desc, store.var, value.var, nextMeaningful(value), test, nextMeaningful(back));
  }
}
