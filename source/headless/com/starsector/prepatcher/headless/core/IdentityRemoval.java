package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.List;

/** RC10 only. Preserve the first matching element, list object, iterator invalidation and listener order. */
public final class IdentityRemoval {
  public static final String REPO = "com/fs/util/container/repo/ObjectRepository";
  private static volatile boolean installed;
  private static final String ORIGINAL = "(Ljava/lang/Object;)Z";
  private static final String REPLACEMENT = "(Ljava/util/List;Ljava/lang/Object;)Z";
  private static final ClassValue<Boolean> IDENTITY = new ClassValue<>() {
    @Override
    protected Boolean computeValue(Class<?> type) {
      try {
        return type.getClassLoader() == IdentityRemoval.class.getClassLoader()
            && type.getPackageName().equals("com.fs.starfarer.combat.entities")
            && type.getMethod("equals", Object.class).getDeclaringClass() == Object.class;
      } catch (ReflectiveOperationException | LinkageError | SecurityException unknown) {
        return false;
      }
    }
  };
  public static boolean remove(List<?> list, Object needle) {
    if (list.getClass() != ArrayList.class || list.size() < 16 || needle == null || !IDENTITY.get(needle.getClass()))
      return list.remove(needle);
    var values = (ArrayList<?>) list;
    for (int i = 0, n = values.size(); i < n; i++) {
      if (values.get(i) == needle) {
        values.remove(i);
        return true;
      }
    }
    return false;
  }

  private static boolean site(CodeElement element) {
    return element instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
        && i.owner().asInternalName().equals("java/util/List") && i.name().equalsString("remove")
        && i.type().equalsString(ORIGINAL);
  }
  private IdentityRemoval() {}

  public static boolean installed() {
    return installed;
  }

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(REPO)) throw new IllegalArgumentException("Expected " + REPO);
    var target = model.methods().stream()
        .filter(m -> m.methodName().equalsString("remove") && m.methodType().equalsString(ORIGINAL)).findFirst()
        .orElseThrow();
    var ops = target.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    var sites = ops.stream().filter(IdentityRemoval::site).toList();
    if (sites.size() != 1) throw new IllegalStateException("Expected a single List.remove in " + REPO);
    int i = ops.indexOf(sites.getFirst());
    if (i < 2 || i + 1 >= ops.size() || !(ops.get(i - 2) instanceof LoadInstruction list) || list.slot() != 6
        || !(ops.get(i - 1) instanceof LoadInstruction needle) || needle.slot() != 1
        || ops.get(i + 1).opcode() != Opcode.POP)
      throw new IllegalStateException("Unknown removal operands");
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(target::equals, (b, e) -> {
      if (site(e)) b.invokestatic(ClassDesc.of(IdentityRemoval.class.getName()), "remove",
          MethodTypeDesc.ofDescriptor(REPLACEMENT));
      else b.with(e);
    }));
    installed = true;
    return result;
  }
}
