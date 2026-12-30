package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.lang.constant.MethodTypeDesc;
import java.util.Set;

import static java.lang.constant.ConstantDescs.*;

/** RC10 takes a fresh snapshot before dispatching each group of range modifiers. */
public final class WeaponListeners {
  public static final String UTIL = "com/fs/starfarer/api/combat/listeners/CombatListenerUtil";
  private static final String RANGE = "(Lcom/fs/starfarer/api/combat/ShipAPI;Lcom/fs/starfarer/api/combat/WeaponAPI;)F";
  private static final Set<String> METHODS =
      Set.of("getWeaponRangePercentMod", "getWeaponRangeMultMod", "getWeaponRangeFlatMod",
          "getWeaponBaseRangePercentMod", "getWeaponBaseRangeMultMod", "getWeaponBaseRangeFlatMod");

  private static volatile boolean installed;
  private WeaponListeners() {}

  public static boolean installed() {
    return installed;
  }

  public static byte[] utility(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(UTIL)) throw new IllegalArgumentException(UTIL);
    int[] count = {0};
    var output = cf.transformClass(model, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeAttribute code)
          || !METHODS.contains(code.parent().orElseThrow().methodName().stringValue())
          || !code.parent().orElseThrow().methodType().equalsString(RANGE)) {
        mb.with(element);
        return;
      }
      var ops = code.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
      int[] offsets = new int[ops.size() + 1];
      for (int i = 0; i < ops.size(); i++) offsets[i + 1] = offsets[i] + ops.get(i).sizeInBytes();
      // Base percent checks just the ship. Five other methods also check its manager.
      int j = ops.size() - 25;
      if ((j != 4 && j != 7) || code.maxLocals() != 5 || !code.exceptionHandlers().isEmpty()
          || !(ops.get(j - 1) instanceof BranchInstruction end && end.opcode() == Opcode.IFNULL
              && code.labelToBci(end.target()) == offsets[j + 23])
          || !(ops.get(j) instanceof NewObjectInstruction n
              && n.className().asInternalName().equals("java/util/ArrayList"))
          || ops.get(j + 1).opcode() != Opcode.DUP || ops.get(j + 2).opcode() != Opcode.ALOAD_0
          || !(ops.get(j + 3) instanceof ConstantInstruction.LoadConstantInstruction)
          || !(ops.get(j + 4) instanceof InvokeInstruction getter && getter.name().equalsString("getListeners")
              && getter.owner().asInternalName().equals("com/fs/starfarer/api/combat/ShipAPI")
              && getter.type().equalsString("(Ljava/lang/Class;)Ljava/util/List;"))
          || !(ops.get(j + 5) instanceof InvokeInstruction init && init.name().equalsString("<init>")
              && init.type().equalsString("(Ljava/util/Collection;)V") && init.owner().equals(n.className()))
          || !(ops.get(j + 6) instanceof InvokeInstruction iterator && iterator.name().equalsString("iterator")
              && iterator.type().equalsString("()Ljava/util/Iterator;") && iterator.owner().equals(n.className()))
          || !(ops.get(j + 7) instanceof StoreInstruction store && store.slot() == 4)
          || !(ops.get(j + 8) instanceof BranchInstruction loop && loop.opcode() == Opcode.GOTO
              && code.labelToBci(loop.target()) == offsets[j + 20])
          || !(ops.get(j + 9) instanceof LoadInstruction row && row.slot() == 4)
          || !(ops.get(j + 10) instanceof InvokeInstruction next && next.name().equalsString("next")
              && next.owner().asInternalName().equals("java/util/Iterator")
              && next.type().equalsString("()Ljava/lang/Object;"))
          || ops.get(j + 11).opcode() != Opcode.CHECKCAST
          || !(ops.get(j + 20) instanceof LoadInstruction test && test.slot() == 4)
          || !(ops.get(j + 21) instanceof InvokeInstruction more && more.name().equalsString("hasNext")
              && more.owner().equals(next.owner()) && more.type().equalsString("()Z"))
          || !(ops.get(j + 22) instanceof BranchInstruction body && body.opcode() == Opcode.IFNE
              && code.labelToBci(body.target()) == offsets[j + 9]))
        throw new IllegalStateException(
            "RC10 weapon range listener snapshot " + code.parent().orElseThrow().methodName());
      // Keep the receiver tests, getListeners, and the complete CHECKCAST ... FSTORE callback body.
      // Slot 4 becomes the array and slot 5 the next index. A singleton goes straight to the
      // callback with its captured reference on the stack and a null array marking end of traversal.
      int[] pc = {0};
      var single = new Label[1];
      mb.transformCode(code, (b, e) -> {
        if (!(e instanceof Instruction)) {
          b.with(e);
          return;
        }
        switch (pc[0]++ - j) {
          case 0, 1, 6, 22 -> {
          } // NEW, DUP, iterator(), IFNE
          case 5 -> {
            count[0]++;
            var list = n.className().asSymbol();
            single[0] = b.newLabel();
            var foreign = b.newLabel();
            var array = b.newLabel();
            var nonempty = b.newLabel();
            b.dup().ifnull(foreign).dup().invokevirtual(CD_Object, "getClass", MethodTypeDesc.of(CD_Class)).ldc(list)
                .if_acmpne(foreign).checkcast(list).dup().invokevirtual(list, "isEmpty", MethodTypeDesc.of(CD_boolean))
                .ifeq(nonempty).pop().goto_(end.target()).labelBinding(nonempty).dup()
                .invokevirtual(list, "size", MethodTypeDesc.of(CD_int)).iconst_1().if_icmpne(array).iconst_0()
                .invokevirtual(list, "get", MethodTypeDesc.of(CD_Object, CD_int)).aconst_null().astore(4).iconst_0()
                .istore(5).goto_(single[0])
                // ArrayList(Collection) protects against a foreign toArray returning a shared array.
                .labelBinding(foreign).astore(4).new_(list).dup().aload(4).with(init).labelBinding(array)
                .invokevirtual(list, "toArray", MethodTypeDesc.of(CD_Object.arrayType())).iconst_0().istore(5);
          }
          case 10 -> b.iload(5).iinc(5, 1).aaload();
          case 11 -> b.labelBinding(single[0]).with(e);
          case 21 -> b.ifnull(end.target()).iload(5).aload(4).arraylength().if_icmplt(body.target());
          default -> b.with(e);
        }
      });
    }));
    if (count[0] != METHODS.size()) throw new IllegalStateException("RC10 weapon range listener snapshots");
    installed = true;
    return output;
  }
}
