package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.security.*;
import java.util.*;

/** RC10 startup callbacks that assume a graphics or audio device, or inspect fields renamed by PP. */
public final class PackCompat {
  private PackCompat() {}

  public static final String CMU = "cmu/shaders/BaseRenderPlugin";
  public static final String FIELD = "data/scripts/autopilotwithgates/util/UiUtil$5$1";
  public static final String BUTTONS = "data/scripts/autopilotwithgates/util/UiUtil$6$1";
  public static final String VOPT = "DeCell/VOpt/Plugins/ModPlugin";
  public static final String DIVISION = "divisionai/DynamicBattleMusicController";
  private static final Map<String, String> expected =
      Map.of(FIELD, "d8d179a3e6d7cdd83d2b0e965a5936f7e20b63c2da3f23247cd15ea935ebb9b1", BUTTONS,
          "d400633cd4e25f620a98c4e3ed813cfcdb01525a2d446729d40ffe8d7346a678", VOPT,
          "898acaf2fc85760b1ba6701c3821e0b30eb9d53a90308720f16c221ecf74dec7", DIVISION,
          "51f3749d7fedfe82f22b8a96162104e39dc8e1987749530cf8bff86a385bdb64");

  /** Apply before Prepatcher. Use original=true with the original LWJGL classes. */
  public static byte[] apply(String name, byte[] input, boolean original) {
    if (CMU.equals(name)) return noGpuLifecycle(input);
    if (name == null || !expected.containsKey(name)) return null;
    if (DIVISION.equals(name) && !original) return null;
    if (!"JAVA27_STANDARD".equals(System.getProperty("starsector.prepatcher.javaCompatibilityProfile"))
        || System.getProperty("fr.version") != null)
      throw new IllegalStateException("PackCompat requires PP JAVA27_STANDARD");
    try {
      var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!expected.get(name).equals(sha)) throw new IllegalStateException("Unexpected bytecode " + name + " " + sha);
      boolean dds = name.equals(VOPT);
      int[] n = {0};
      var cf = ClassFile.of();
      var model = cf.parse(input);
      if (DIVISION.equals(name)) return noAudioContext(cf, model);
      var output = cf.transformClass(model,
          ClassTransform.transformingMethodBodies(
              m -> dds ? m.methodName().equalsString("onApplicationLoad") && m.methodType().equalsString("()V")
                  : m.methodName().equalsString("visitFieldInsn")
                      && m.methodType().equalsString("(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
              (cb, e) -> {
                if (dds && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                    && i.owner().asInternalName().equals("DeCell/VOpt/DDSOverriding")
                    && i.name().equalsString("HandleDDS") && i.type().equalsString("()V")) {
                  n[0]++;
                  cb.nop();
                  return;
                }
                // Both visitors store the raw field name from the class resource in String[].
                // On RC10 all dotted names they store have been normalized by Prepatcher.
                if (!dds && e instanceof Instruction i && i.opcode() == Opcode.AASTORE) {
                  n[0]++;
                  cb.bipush((byte) '.').bipush((byte) '_').invokevirtual(ConstantDescs.CD_String, "replace",
                      MethodTypeDesc.ofDescriptor("(CC)Ljava/lang/String;"));
                }
                cb.with(e);
              }));
      if (n[0] != (dds ? 2 : 1)) throw new IllegalStateException("Unexpected sites in " + name);
      return output;
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(name, e);
    }
  }

  // AL.isCreated triggers Sys.initialize even to report an absent context. Keep the controller's
  // own no-context branch, including volume, layer state and engagement telemetry.
  private static byte[] noAudioContext(ClassFile cf, ClassModel model) {
    int[] sites = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("isOpenAlContextActive") && m.methodType().equalsString("()Z"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("org/lwjgl/openal/AL") && i.name().equalsString("isCreated")
              && i.type().equalsString("()Z")) {
            sites[0]++;
            b.iconst_0();
          } else b.with(e);
        }));
    if (sites[0] != 1) throw new IllegalStateException("Unexpected OpenAL probe in " + DIVISION);
    return out;
  }

  // CMUtils 0.4.1 keeps particle.advance. The three GPU lifecycle methods have no CPU work.
  private static byte[] noGpuLifecycle(byte[] input) {
    var cf = ClassFile.of();
    var methods = Map.of("init", "(Lcom/fs/starfarer/api/combat/CombatEntityAPI;)V", "render",
        "(Lcom/fs/starfarer/api/combat/CombatEngineLayers;Lcom/fs/starfarer/api/combat/ViewportAPI;)V", "cleanup",
        "()V");
    int[] changed = {0};
    byte[] out = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods(
        m -> m.methodType().stringValue().equals(methods.get(m.methodName().stringValue())), (mb, e) -> {
          if (e instanceof CodeModel) {
            mb.withCode(cb -> cb.return_());
            changed[0]++;
          } else mb.with(e);
        }));
    if (changed[0] != 3) throw new IllegalStateException("Expected CMUtils 0.4.1 shader lifecycle");
    return out;
  }
}
