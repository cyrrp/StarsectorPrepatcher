package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.launcher.ModManager.ModSpec;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** One headless profile. A stale position can only cause a miss and the original RC10 scan. */
public final class EnabledModIndex {
  public static final String TARGET = "com/fs/starfarer/launcher/ModManager";
  private static volatile boolean installed;
  private static volatile Map<String, Integer> hints;

  private static boolean plain(Object spec) {
    return spec != null && spec.getClass() == ModSpec.class && ((ModSpec) spec).getId() != null;
  }

  private static Map<String, Integer> index(List<?> mods) {
    var result = HashMap.<String, Integer>newHashMap(mods.size());
    for (int i = 0; i < mods.size(); i++) {
      Object value = mods.get(i);
      if (!plain(value)) break;
      result.putIfAbsent(((ModSpec) value).getId(), i);
    }
    hints = result;
    return result;
  }

  public static boolean contains(List<?> mods, String id) {
    if (id == null || mods == null || mods.getClass() != ArrayList.class || mods.isEmpty()) return false;
    var positions = hints;
    if (positions == null) positions = index(mods);
    Integer slot = positions.get(id);
    if (slot == null || slot >= mods.size()) return false;
    int n = slot;
    Object spec = mods.get(n);
    if (!plain(spec) || !id.equals(((ModSpec) spec).getId())) return false;
    // The exposed list is mutable even without a size change. Never skip a possible
    // exception or overridden getter. Plain RC10 getId() is a single field read.
    for (int i = 0; i < n; i++) if (!plain(mods.get(i))) return false;
    return true;
  }

  private EnabledModIndex() {}

  public static boolean installed() {
    return installed;
  }

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int[] reads = {0};
    byte[] result = cf.transformClass(model,
        ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("isModEnabled") && m.methodType().equalsString("(Ljava/lang/String;)Z")
                && m.flags().has(AccessFlag.SYNCHRONIZED) && !m.flags().has(AccessFlag.STATIC),
            (b, e) -> {
              b.with(e);
              if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
                  && i.owner().asInternalName().equals(TARGET) && i.name().equalsString("getEnabledMods")
                  && i.type().equalsString("()Ljava/util/List;")) {
                b.dup().aload(1)
                    .invokestatic(ClassDesc.of(EnabledModIndex.class.getName()), "contains",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/lang/String;)Z"))
                    .ifThen(hit -> hit.pop().iconst_1().ireturn());
                reads[0]++;
              }
            }));
    if (reads[0] != 1) throw new IllegalStateException("Expected one ModManager.isModEnabled list read");
    installed = true;
    return result;
  }
}
