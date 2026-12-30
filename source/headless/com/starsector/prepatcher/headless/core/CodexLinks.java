package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.constant.ConstantDescs;

/** RC10 caller only. Keep both link passes and the installed blueprint filter intact. */
public final class CodexLinks {
  private CodexLinks() {}

  private static volatile boolean installed;
  public static final String TARGET = "com/fs/starfarer/api/impl/codex/CodexDataV2";
  private static final String ITEMS = "com/fs/starfarer/api/campaign/impl/items/";
  private static final String ENTRY = "com/fs/starfarer/api/impl/codex/CodexEntryPlugin";
  private static final String MULTI = ITEMS + "MultiBlueprintItemPlugin";
  private static final ClassDesc PASS = ClassDesc.ofInternalName(ITEMS + "CodexBlueprints");

  private static boolean call(CodeElement e, String owner, String name, String descriptor) {
    return e instanceof InvokeInstruction i && i.name().equalsString(name) && i.owner().asInternalName().equals(owner)
        && i.type().equalsString(descriptor);
  }

  public static boolean installed() {
    return installed;
  }

  public static byte[] apply(byte[] input) {
    return apply(input, null);
  }

  /** A diagnostic subclass can time each pass and receive finish() on normal return. */
  public static byte[] apply(byte[] input, ClassDesc probe) {
    ClassDesc helper = probe == null ? PASS : probe;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(TARGET)) throw new IllegalArgumentException();
    var method = model.methods().stream()
        .filter(m -> m.methodName().equalsString("linkRelatedEntries") && m.methodType().equalsString("()V"))
        .findFirst().orElseThrow();
    var ops = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    int mark = -1;
    for (int i = 0; i < ops.size(); i++)
      if (call(ops.get(i), "com/fs/starfarer/api/util/ListMap", "getList", "(Ljava/lang/String;)Ljava/util/List;")) {
        if (mark >= 0) throw new IllegalStateException("Duplicate gas giant lookup");
        mark = i;
      }
    if (mark < 0 || !call(ops.get(mark + 3), ENTRY, "getChildren", "()Ljava/util/List;")
        || !call(ops.get(mark + 4), "java/util/List", "iterator", "()Ljava/util/Iterator;")
        || !call(ops.get(mark + 8), "java/util/Iterator", "next", "()Ljava/lang/Object;")
        || !(ops.get(mark + 10) instanceof StoreInstruction store) || store.slot() != 23)
      throw new IllegalStateException("Unknown RC10 special item loop");
    var family = new String[]{"getProvidedShips", "getProvidedFighters", "getProvidedWeapons"};
    int[] count = {0};
    int start = mark;
    var output = cf.transformClass(model, ClassTransform.transformingMethodBodies(method::equals, new CodeTransform() {
      int at = -1, pass;

      @Override
      public void atStart(CodeBuilder b) {
        pass = b.allocateLocal(TypeKind.REFERENCE);
        b.new_(helper).dup().invokespecial(helper, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void)).astore(pass);
      }

      @Override
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof Instruction) at++;
        if (probe != null && e instanceof ReturnInstruction) {
          b.aload(pass).invokevirtual(helper, "finish", MethodTypeDesc.of(ConstantDescs.CD_void));
        } else if (at == start + 4 && e instanceof InvokeInstruction) {
          b.dup().aload(pass).swap().invokevirtual(helper, "children",
              MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.of("java.util.List")));
        } else if (at == start + 10 && e instanceof StoreInstruction) {
          b.dup().aload(pass).swap().invokevirtual(helper, "next",
              MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.ofInternalName(ENTRY)));
        } else if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals(MULTI)) {
          int n = count[0]++;
          if (at <= start + 10 || n >= 3 || !call(i, MULTI, family[n], "()Ljava/util/List;")
              || !(ops.get(at - 1) instanceof LoadInstruction load) || load.slot() != 27)
            throw new IllegalStateException("Unknown RC10 blueprint getter");
          b.dup().aload(pass).swap().ldc(n).aload(23).invokevirtual(helper, "prepare",
              MethodTypeDesc.of(ConstantDescs.CD_void, ClassDesc.ofInternalName(MULTI), ConstantDescs.CD_int,
                  ClassDesc.ofInternalName(ENTRY)));
        }
        b.with(e);
      }
    }));
    if (count[0] != 3) throw new IllegalStateException("Missing RC10 blueprint getter");
    installed = true;
    return output;
  }
}
