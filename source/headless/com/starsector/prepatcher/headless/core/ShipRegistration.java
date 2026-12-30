package com.starsector.prepatcher.headless.core;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;

/** RC10 pending additions. Assign the ship ID inside the engine, before its hullmods run. */
public final class ShipRegistration {
  public static final String TARGET = "com/fs/starfarer/combat/CombatEngine";
  private static final ClassDesc REGISTRY = ClassDesc.of(CombatRegistry.class.getName());

  private ShipRegistration() {}

  /** Apply once to the current CombatEngine bytes before defining the class. */
  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(TARGET)) throw new IllegalArgumentException("Expected " + TARGET);
    int[] sites = {0};
    var hook = ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("new") && m.methodType().equalsString("(Ljava/lang/Object;)V"), (b, e) -> {
          if (e instanceof InvokeInstruction i) {
            if (i.owner().asSymbol().equals(REGISTRY) && i.name().equalsString("added"))
              throw new IllegalStateException("Duplicate RC10 ship registration");
            if (i.opcode() == Opcode.INVOKEVIRTUAL
                && i.owner().asInternalName().equals("com/fs/starfarer/combat/entities/Ship")
                && i.name().equalsString("applyEffectsAfterShipAddedToCombatEngine") && i.type().equalsString("()V")) {
              sites[0]++;
              b.dup().invokestatic(REGISTRY, "added",
                  MethodTypeDesc.ofDescriptor("(Lcom/fs/starfarer/api/combat/ShipAPI;)V"));
            }
          }
          b.with(e);
        });
    byte[] result = cf.transformClass(model, hook);
    if (sites[0] != 1) throw new IllegalStateException("Expected one RC10 ship registration");
    return result;
  }
}
