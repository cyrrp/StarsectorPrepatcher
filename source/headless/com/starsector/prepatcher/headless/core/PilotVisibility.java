package com.starsector.prepatcher.headless.core;

import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;

/** Observe RC10 visibility passes without advancing their display-only faders on the owner. */
public final class PilotVisibility {
  private static final String FOG = "com/fs/starfarer/combat/new/S";
  private static final ThreadLocal<PilotVisibility> listener = new ThreadLocal<>();
  private static volatile boolean installed;

  public record Circle(int id, float x, float y, float radius) {}

  private final IdentityHashMap<Object, Integer> sources = new IdentityHashMap<>();
  private final IdentityHashMap<Object, List<Circle>> passes = new IdentityHashMap<>();

  private PilotVisibility() {}

  public static void begin() { listener.set(new PilotVisibility()); }

  public static void end() { listener.remove(); }

  public static void reset(Object fog) {
    var capture = listener.get();
    if (capture != null) capture.passes.computeIfAbsent(fog, _ -> new ArrayList<>()).clear();
  }

  public static void reveal(Object fog, Object source, float x, float y, float radius) {
    var capture = listener.get();
    if (capture == null) return;
    int id = capture.sources.computeIfAbsent(source, _ -> capture.sources.size() + 1);
    capture.passes.computeIfAbsent(fog, _ -> new ArrayList<>()).add(new Circle(id, x, y, radius));
  }

  // Resolve the POV only at snapshot time. Asking CombatEngine for it earlier can create a ship.
  public static List<Circle> circles(Object fog) {
    var capture = listener.get();
    if (capture == null) return List.of();
    if (!installed) throw new IllegalStateException("Missing RC10 visibility hooks");
    return capture.passes.getOrDefault(fog, List.of());
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (!FOG.equals(name)) return null;
    var cf = ScriptHierarchy.reader(loader);
    var observer = PilotVisibility.class.describeConstable().orElseThrow();
    int[] matches = new int[2];
    var reset = ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("updateVisibility")
        && m.methodType().equalsString("()V") && !m.flags().has(AccessFlag.STATIC), new CodeTransform() {
          public void atStart(CodeBuilder b) {
            b.aload(0).invokestatic(observer, "reset", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)V"));
            ++matches[0];
          }

          public void accept(CodeBuilder b, CodeElement e) { b.with(e); }
        });
    var reveal = ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("revealAroundPoint")
        && m.methodType().equalsString("(Ljava/lang/Object;FFF)V") && !m.flags().has(AccessFlag.STATIC), (b, e) -> {
          if (e instanceof ReturnInstruction r && r.opcode() == Opcode.RETURN) {
            b.aload(0).aload(1).fload(2).fload(3).fload(4).invokestatic(observer, "reveal",
                MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;FFF)V"));
            ++matches[1];
          }
          b.with(e);
        });
    var result = cf.transformClass(cf.parse(input), reset.andThen(reveal));
    if (matches[0] != 1 || matches[1] != 1) throw new IllegalStateException("Unexpected RC10 visibility pass");
    installed = true;
    return result;
  }
}
