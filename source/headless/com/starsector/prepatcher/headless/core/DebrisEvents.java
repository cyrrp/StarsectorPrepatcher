package com.starsector.prepatcher.headless.core;

import com.starsector.prepatcher.headless.CombatEvent.Debris;
import com.starsector.prepatcher.headless.CombatEvent.Debris.*;
import java.awt.Color;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;

/** RC10 battle worker. Capture immutable visual inputs, before viewport culling or any visual RNG. */
public final class DebrisEvents implements ClassFileTransformer {
  private static final String TARGET = "com/fs/starfarer/renderers/damage/DebrisParticleSystem";
  private static final String VECTOR = "Lorg/lwjgl/util/vector/Vector2f;";
  private static final String PAIR = "(" + VECTOR + VECTOR;
  private static final String HIT = PAIR + "FFF)V";
  private static final String BURST = PAIR + "L" + TARGET + "$o;IFFFFFLjava/awt/Color;)V";
  private static final String BURST_EVENT = PAIR + "Ljava/lang/Enum;IFFFFFLjava/awt/Color;)V";
  private static final ClassDesc BRIDGE = DebrisEvents.class.describeConstable().orElseThrow();

  private static volatile Consumer<? super Debris> listener;
  private static volatile boolean installed;
  private static volatile Throwable failure;

  private final boolean events;

  private DebrisEvents(boolean events) {
    this.events = events;
  }

  public static void observe(Consumer<? super Debris> observer) {
    listener = observer;
  }

  public static void hit(Vector2f point, Vector2f velocity, float angle, float hpAfter, float hullDamage) {
    var sink = listener;
    if (sink != null && hullDamage != 0f)
      sink.accept(new Hit(point.x, point.y, velocity.x, velocity.y, angle, hpAfter, hullDamage));
  }

  public static void burst(Vector2f point, Vector2f velocity, Enum<?> size, int count, float angle, float spread,
      float minSpeed, float speedRange, float maxSpin, Color color) {
    var sink = listener;
    if (sink != null && count > 0) sink.accept(new Burst(point.x, point.y, velocity.x, velocity.y, size.name(), count,
        angle, spread, minSpeed, speedRange, maxSpin, color == null ? null : color.getRGB() & 0xffffff));
  }

  public static void register(Instrumentation inst) {
    register(inst, true);
  }

  /** Select the two spawn bodies once, after Prepatcher and before combat RNG instrumentation. */
  public static void register(Instrumentation inst, boolean events) {
    inst.addTransformer(new DebrisEvents(events));
  }

  // Instrumentation ignores transformer exceptions. Check this after engine construction and before combat.
  public static void requireInstalled() {
    if (!installed || failure != null)
      throw new IllegalStateException("DebrisParticleSystem event capture unavailable", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name)) return null;
    try {
      byte[] output = apply(input);
      installed = true;
      return output;
    } catch (RuntimeException | LinkageError problem) {
      failure = problem;
      throw problem;
    }
  }

  private byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!TARGET.equals(model.thisClass().asInternalName()))
      throw new IllegalArgumentException("Unexpected debris class");
    int[] matches = new int[2];
    byte[] result = cf.transformClass(model,
        ClassTransform.transformingMethods(
            method -> method.methodName().equalsString("spawnDebris")
                && (method.methodType().equalsString(HIT) || method.methodType().equalsString(BURST)),
            (builder, element) -> {
              if (!(element instanceof CodeModel code)) {
                builder.with(element);
                return;
              }
              boolean hit = code.parent().orElseThrow().methodType().equalsString(HIT);
              checkVisualBody(code, hit);
              matches[hit ? 0 : 1]++;
              builder.withCode(b -> {
                // Both paths work before the first advance has initialized the debris viewport.
                if (!events) {
                  b.return_();
                  return;
                }
                b.aload(1).aload(2);
                if (hit) {
                  b.fload(3).fload(4).fload(5).invokestatic(BRIDGE, "hit", MethodTypeDesc.ofDescriptor(HIT));
                } else {
                  b.aload(3).iload(4).fload(5).fload(6).fload(7).fload(8).fload(9).aload(10).invokestatic(BRIDGE,
                      "burst", MethodTypeDesc.ofDescriptor(BURST_EVENT));
                }
                b.return_();
              });
            }));
    if (matches[0] != 1 || matches[1] != 1) throw new IllegalStateException("Expected both RC10 spawnDebris overloads");
    return result;
  }

  // Reject unexpected effects in the two replaced bodies. Keep the explicit-cone overload and the
  // colorless forwarding overload intact, including their delegation to the terminal burst method.
  private static void checkVisualBody(CodeModel code, boolean hit) {
    int calls = 0, random = 0;
    boolean viewport = false, delegate = false, add = false;
    for (var element : code) {
      if (!(element instanceof Instruction insn)) continue;
      if (insn.opcode() == Opcode.PUTFIELD || insn.opcode() == Opcode.PUTSTATIC
          || insn.opcode() == Opcode.INVOKEDYNAMIC)
        throw new IllegalStateException("Unexpected side effect in spawnDebris");
      if (!(insn instanceof InvokeInstruction call)) continue;
      calls++;
      String owner = call.owner().asInternalName();
      String method = call.name().stringValue();
      switch (owner) {
        case "java/lang/Math" -> {
          if ("random".equals(method)) random++;
        }
        case "com/fs/starfarer/combat/CombatViewport" -> viewport = "isNearViewport".equals(method);
        case TARGET -> delegate = "spawnDebris".equals(method) && call.type().equalsString(PAIR + "FFFF)V");
        case "com/fs/graphics/particle/DynamicParticleGroup" -> add = "add".equals(method);
        case "com/fs/graphics/particle/GenericTextureParticle", "java/awt/Color" -> {
        }
        default -> throw new IllegalStateException("Unexpected spawnDebris call to " + owner + "." + method);
      }
    }
    if (hit ? !(calls == 3 && random == 1 && viewport && delegate) : !(calls == 35 && random == 10 && add))
      throw new IllegalStateException("Unexpected RC10 spawnDebris body");
  }
}
