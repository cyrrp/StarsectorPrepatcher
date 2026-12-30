package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;

/** Keep every subtraction in RC10 Ship.setFacing. Stop only when the backward edge cannot make progress. */
public final class FacingGuard {
  public static final String SHIP = "com/fs/starfarer/combat/entities/Ship";
  private static volatile boolean installed;
  private static volatile IllegalStateException failure;

  private FacingGuard() {}

  /** Check even if a mod caught the exception. Require the hook once Ship has loaded. */
  public static void check(boolean required) {
    var problem = failure;
    if (problem != null) throw problem;
    if (required && !installed) throw new IllegalStateException("No Ship.setFacing instrumentation");
  }

  public static float subtract(float facing, float turn) {
    float next = facing - turn;
    if (next == facing) {
      var problem = new IllegalStateException(
          "Ship.setFacing cannot decrease " + facing + " (" + Float.toHexString(facing) + ") by " + turn);
      failure = problem;
      throw problem;
    }
    return next;
  }

  private static boolean method(MethodModel m) {
    return m.methodName().equalsString("setFacing") && m.methodType().equalsString("(F)V");
  }

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var ship = cf.parse(input);
    if (!ship.thisClass().asInternalName().equals(SHIP)) throw new IllegalArgumentException("Expected Ship");
    var body = ship.methods().stream().filter(FacingGuard::method).findFirst().orElseThrow().code().orElseThrow();
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    if (ops.size() != 21 || ops.get(1).opcode() != Opcode.FLOAD_1
        || !(ops.get(2) instanceof ConstantInstruction k && Float.valueOf(360).equals(k.constantValue()))
        || ops.get(3).opcode() != Opcode.FSUB || ops.get(4).opcode() != Opcode.FSTORE_1
        || !(ops.get(6) instanceof ConstantInstruction limit && Float.valueOf(360).equals(limit.constantValue()))
        || ops.get(7).opcode() != Opcode.FCMPL || ops.get(8).opcode() != Opcode.IFGT
        || !(ops.get(19) instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESPECIAL
            && call.name().equalsString("setFacing")
            && call.owner().asInternalName().equals("com/fs/starfarer/combat/entities/BaseEntity")
            && call.type().equalsString("(F)V")))
      throw new IllegalArgumentException("Unexpected RC10 facing loop");

    int[] changed = {0};
    var bytes = cf.transformClass(ship, ClassTransform.transformingMethodBodies(FacingGuard::method, (b, e) -> {
      if (e instanceof Instruction i && i.opcode() == Opcode.FSUB) {
        changed[0]++;
        b.invokestatic(FacingGuard.class.describeConstable().orElseThrow(), "subtract",
            MethodTypeDesc.ofDescriptor("(FF)F"));
      } else b.with(e);
    }));
    if (changed[0] != 1) throw new IllegalArgumentException("Expected a single turn subtraction");
    installed = true;
    return bytes;
  }
}
