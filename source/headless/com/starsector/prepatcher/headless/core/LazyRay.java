package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.security.*;
import java.util.*;

/** RC10 only. Apply on original class bytes before any call-site transforms. */
public final class LazyRay {
  private LazyRay() {}

  public static final String TARGET = "com/fs/starfarer/combat/entities/K";
  private static final String EXPECTED = "17fdfabbec28479df5be30d5802602fb342d75234929d3b868982269e827107a";
  private static final ClassDesc LINE = ClassDesc.of("com.fs.graphics.particle.TexturedLine");

  /** Returns the input unchanged for any unrelated class. Refuses an unknown K. */
  public static byte[] apply(String name, byte[] input) {
    if (!TARGET.equals(name)) return input;
    try {
      var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!EXPECTED.equals(hash)) throw new IllegalArgumentException("Unrecognized K bytes: " + hash);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var init = model.methods().stream()
        .filter(m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("()V")).findFirst()
        .orElseThrow().code().orElseThrow();
    // This straight-line tail uses only local 0, with empty stack on entry and exit.
    var tail = new ArrayList<Instruction>();
    int offset = 0;
    for (var element : init) if (element instanceof Instruction i) {
      if (offset >= 73 && offset < 139) tail.add(i);
      offset += i.sizeInBytes();
    }
    if (offset != 140 || tail.stream().mapToInt(Instruction::sizeInBytes).sum() != 66)
      throw new IllegalStateException("Unexpected ray initializer");
    var cut = ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("<init>") && m.methodType().equalsString("()V"), new CodeTransform() {
          int bci;
          public void accept(CodeBuilder b, CodeElement e) {
            int start = bci;
            if (e instanceof Instruction i) {
              bci += i.sizeInBytes();
              if (start >= 73 && start < 139) return;
            }
            b.with(e);
          }
        });
    var add = ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("render") && m.methodType().equalsString("()V"), new CodeTransform() {
          public void atStart(CodeBuilder b) {
            b.aload(0).getfield(ClassDesc.ofInternalName(TARGET), "float", LINE).ifThen(Opcode.IFNULL,
                block -> tail.forEach(block::with));
          }
          public void accept(CodeBuilder b, CodeElement e) {
            b.with(e);
          }
        });
    return cf.transformClass(model, cut.andThen(add));
  }
}
