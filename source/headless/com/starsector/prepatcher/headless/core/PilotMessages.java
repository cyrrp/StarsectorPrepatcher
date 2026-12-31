package com.starsector.prepatcher.headless.core;

import java.lang.classfile.ClassTransform;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.function.BiConsumer;

/** Observe completed RC10 combat messages on the battle owner thread. */
public final class PilotMessages {
  private static final String WIDGET = "com/fs/starfarer/o0OO/oo" + "O".repeat(254);
  private static final String ARGS = "(I[Ljava/lang/Object;)";
  private static final ThreadLocal<BiConsumer<Integer, Object[]>> listener = new ThreadLocal<>();

  private PilotMessages() {}

  public static void listen(BiConsumer<Integer, Object[]> sink) {
    if (sink == null) listener.remove();
    else listener.set(sink);
  }

  public static void event(int priority, Object[] parts) {
    var sink = listener.get();
    if (sink != null) sink.accept(priority, parts);
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!WIDGET.equals(name)) return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    var entry = model.methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString(ARGS + "Lcom/fs/starfarer/o0OO/Object/D;")
        && !m.flags().has(AccessFlag.STATIC) && m.code().isPresent()).findFirst().orElseThrow();
    var hook = MethodTypeDesc.ofDescriptor(ARGS + "V");
    int[] exits = {0};
    var result = cf.transformClass(model, ClassTransform.transformingMethods(m -> m == entry,
        MethodTransform.transformingCode((b, e) -> {
          if (e instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN) {
            // Leave the native message on the stack, including its identity for chained calls.
            b.iload(1).aload(2).invokestatic(PilotMessages.class.describeConstable().orElseThrow(), "event", hook);
            ++exits[0];
          }
          b.with(e);
        })));
    if (exits[0] != 1) throw new IllegalStateException("Expected one RC10 combat message return");
    return result;
  }
}
