package com.starsector.prepatcher.headless.core;

import java.lang.classfile.ClassTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.AccessFlag;
import java.util.function.Consumer;

/** Observe only calls that CombatEngine has forwarded to the player's native status list. */
public final class PilotStatuses {
  private static final String LIST = "com/fs/starfarer/o0OO/Oo" + "O".repeat(254) + "/C";
  private static final String ARGS = "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z";
  private static final ThreadLocal<Consumer<Row>> listener = new ThreadLocal<>();

  public record Row(Object key, String icon, String name, String text, boolean debuff, boolean reorder) {}

  private PilotStatuses() {}

  public static void listen(Consumer<Row> sink) {
    if (sink == null) listener.remove();
    else listener.set(sink);
  }

  public static void event(Object key, String icon, String name, String text, boolean debuff, boolean reorder) {
    var sink = listener.get();
    if (sink != null) sink.accept(new Row(key, icon, name, text, debuff, reorder));
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!"com/fs/starfarer/combat/CombatEngine".equals(name)) return null;
    var cf = ScriptHierarchy.reader(loader);
    int[] sites = {0};
    var result = cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("maintainStatusForPlayerShip") && m.methodType().equalsString(ARGS + ")V")
            && !m.flags().has(AccessFlag.STATIC), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(LIST) && i.name().equalsString("maintainStatusFor")
              && i.type().equalsString(ARGS + "Z)V")) {
            // Keep the receiver on the stack. Copy the actual arguments after the native call succeeds.
            var type = i.typeSymbol();
            int[] slots = new int[type.parameterCount()];
            for (int j = slots.length - 1; j >= 0; --j) {
              var kind = TypeKind.from(type.parameterType(j));
              slots[j] = b.allocateLocal(kind);
              b.storeLocal(kind, slots[j]);
            }
            for (int j = 0; j < slots.length; ++j) b.loadLocal(TypeKind.from(type.parameterType(j)), slots[j]);
            b.with(i);
            for (int j = 0; j < slots.length; ++j) b.loadLocal(TypeKind.from(type.parameterType(j)), slots[j]);
            b.invokestatic(PilotStatuses.class.describeConstable().orElseThrow(), "event", type);
            ++sites[0];
          } else b.with(e);
        }));
    if (sites[0] != 1) throw new IllegalStateException("Expected one RC10 status list call");
    return result;
  }
}
