package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.MethodTypeDesc;

import static java.lang.constant.ConstantDescs.CD_String;

/** Skip compiling RC10's source-mod regex when its quoted directory cannot occur in the path. */
public final class SpecSource {
  public static final String TARGET = "com/fs/starfarer/loading/SpecStore";
  private static final String MOD = "com/fs/starfarer/launcher/ModManager$ModSpec";
  private static final String BUILDER = "java/lang/StringBuilder";
  private static final String APPEND = "(Ljava/lang/String;)Ljava/lang/StringBuilder;";
  private static volatile boolean installed;

  private SpecSource() {}

  public static boolean installed() {
    return installed;
  }

  private static boolean call(Instruction e, String owner, String name, String descriptor) {
    return e instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var method = model.methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString("(Ljava/lang/String;)L" + MOD + ";")).findFirst().orElseThrow();
    var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int i = 0;
    while (i < code.size() && !call(code.get(i), MOD, "getDirName", "()Ljava/lang/String;")) i++;
    if (i < 6 || i + 7 >= code.size() || code.get(i - 6).opcode() != Opcode.ALOAD_0
        || !(code.get(i - 5) instanceof NewObjectInstruction n) || !n.className().asInternalName().equals(BUILDER)
        || code.get(i - 4).opcode() != Opcode.DUP
        || !(code.get(i - 3) instanceof ConstantInstruction p) || !".*mods.".equals(p.constantValue())
        || !call(code.get(i - 2), BUILDER, "<init>", "(Ljava/lang/String;)V")
        || code.get(i - 1).opcode() != Opcode.ALOAD_1
        || !call(code.get(i + 1), "java/util/regex/Pattern", "quote", "(Ljava/lang/String;)Ljava/lang/String;")
        || !call(code.get(i + 2), BUILDER, "append", APPEND)
        || !(code.get(i + 3) instanceof ConstantInstruction s) || !".*".equals(s.constantValue())
        || !call(code.get(i + 4), BUILDER, "append", APPEND)
        || !call(code.get(i + 5), BUILDER, "toString", "()Ljava/lang/String;")
        || !call(code.get(i + 6), "java/lang/String", "matches", "(Ljava/lang/String;)Z")
        || !(code.get(i + 7) instanceof BranchInstruction miss) || miss.opcode() != Opcode.IFEQ)
      throw new IllegalStateException("Unknown RC10 source-mod regex");

    int[] at = {i};
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method, (b, e) -> {
      b.with(e);
      if (e instanceof Instruction && at[0]-- == 0) {
        // [path, builder, directory]. Read the virtual getter once. Leave null to Pattern.quote.
        b.dup().ifThen(Opcode.IFNONNULL, valid -> valid.dup().aload(0).swap()
            .invokevirtual(CD_String, "contains", MethodTypeDesc.ofDescriptor("(Ljava/lang/CharSequence;)Z"))
            .ifThen(Opcode.IFEQ, absent -> absent.pop().pop2().goto_(miss.target())));
      }
    }));
    if (at[0] >= 0) throw new IllegalStateException("Missing RC10 source-mod check");
    installed = true;
    return result;
  }
}
