package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.*;
import java.lang.classfile.instruction.*;

/**
 * BoxUtil 1.6.3 unconditionally tries GL threads (even without shader support),
 * then depends on their programs. Keep initPre and CPU registration, decline late
 * GPU bootstrap on a no-context backend. Leave isGlobalInitialized/glValid false.
 */
public final class NoGpuBoxUtil {
  private NoGpuBoxUtil() {}

  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int[] changed = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("globalInitLater") && m.methodType().equalsString("()V"), (mb, e) -> {
          if (e instanceof CodeModel code) {
            for (String method : new String[]{"initCore", "initOptional"}) {
              if (!code.elementStream()
                  .anyMatch(x -> x instanceof InvokeInstruction i
                      && i.owner().asInternalName().equals("org/boxutil/manager/ShaderCore")
                      && i.name().equalsString(method) && i.type().equalsString("()V")))
                throw new IllegalStateException("Expected BoxUtil 1.6.3");
            }
            // Retain the normal capability check so render plugins see that
            // this backend did not initialise shaders, OpenCL or GPU trails.
            var check = code.elementStream().filter(e1 -> e1 instanceof InvokeInstruction i
                && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals("org/boxutil/config/BoxConfigs")
                && i.name().equalsString("sysCheck") && i.type().equalsString("()V"))
                .findFirst().orElseThrow(() -> new IllegalStateException("Expected BoxUtil capability check"));
            mb.withCode(cb -> cb.with(check).return_());
            changed[0]++;
          } else mb.with(e);
        }));
    if (changed[0] != 1) throw new IllegalStateException("Expected one late BoxUtil GPU initializer");
    return out;
  }
}
