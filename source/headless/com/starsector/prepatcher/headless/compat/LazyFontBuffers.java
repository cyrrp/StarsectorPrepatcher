package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;

/** Keep LazyFont layout, disposal and deferred cleanup. LazyFontPanel handles drawing in the local client. */
public final class LazyFontBuffers {
  private static final String FONT = "org/lazywizard/lazylib/ui/LazyFont";
  static final String TEXT = FONT + "$DrawableString";
  private static final String HANDLER = FONT + "$MemoryHandler";
  private static final String INIT = "<init>(L" + FONT + ";Ljava/lang/String;FFFLjava/awt/Color;)V";
  private static int textId;

  private LazyFontBuffers() {}

  // The text object keeps its own ID for logging and disposal. Layout never reads VBO storage.
  public static synchronized int newTextId() {
    return ++textId;
  }

  public static byte[] apply(String name, byte[] input) {
    boolean text = TEXT.equals(name);
    if (!text && !HANDLER.equals(name)) return null;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!name.equals(model.thisClass().asInternalName())) throw new IllegalStateException("Expected " + name);
    String release = text ? "dispose()V" : "checkClean()V";
    int[] changed = {0};
    byte[] result = cf.transformClass(model, ClassTransform.transformingMethods((mb, e) -> {
      if (!(e instanceof CodeModel body)) {
        mb.with(e);
        return;
      }
      var method = body.parent().orElseThrow();
      String signature = method.methodName().stringValue() + method.methodType().stringValue();
      boolean create = text && signature.equals(INIT);
      if (!create && !signature.equals(release)) {
        mb.with(e);
        return;
      }
      var code = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
      int site = -1;
      for (int i = 0; i < code.size(); i++) {
        if (!(code.get(i) instanceof InvokeInstruction call) || !call.owner().asInternalName().startsWith("org/lwjgl/"))
          continue;
        if (site != -1 || call.opcode() != Opcode.INVOKESTATIC
            || !call.owner().asInternalName().equals("org/lwjgl/opengl/GL15")
            || !call.name().equalsString(create ? "glGenBuffers" : "glDeleteBuffers")
            || !call.type().equalsString(create ? "()I" : "(I)V"))
          throw new IllegalStateException("Unexpected LWJGL call in " + name + "." + signature);
        site = i;
      }
      int neighbor = site + (create ? 1 : -1);
      if (site < 0 || neighbor < 0 || neighbor >= code.size() || !bufferId(code.get(neighbor), text, create))
        throw new IllegalStateException("Unexpected buffer ID in " + name + "." + signature);
      changed[0]++;
      mb.transformCode(body, (b, part) -> {
        if (part instanceof InvokeInstruction i && i.owner().asInternalName().equals("org/lwjgl/opengl/GL15")) {
          if (create)
            b.invokestatic(LazyFontBuffers.class.describeConstable().orElseThrow(), "newTextId", i.typeSymbol());
          else b.pop();
        } else b.with(part);
      });
    }));
    if (changed[0] != (text ? 2 : 1)) throw new IllegalStateException("Missing LazyFont methods in " + name);
    return result;
  }

  private static boolean bufferId(Instruction instruction, boolean text, boolean create) {
    if (text)
      return instruction instanceof FieldInstruction f && f.opcode() == (create ? Opcode.PUTFIELD : Opcode.GETFIELD)
          && f.owner().asInternalName().equals(TEXT) && f.name().equalsString("bufferId") && f.type().equalsString("I");
    return instruction instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
        && i.owner().asInternalName().equals("java/lang/Integer") && i.name().equalsString("intValue")
        && i.type().equalsString("()I");
  }
}
