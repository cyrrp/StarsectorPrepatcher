import java.lang.classfile.*;
import java.lang.classfile.instruction.*;

/**
 * BoxUtil 1.6.3 unconditionally tries GL threads (even without shader support),
 * then depends on their programs. Keep initPre and CPU registration, decline late
 * GPU bootstrap on a no-context backend. Leave isGlobalInitialized/glValid false.
 */
final class NoGpuBoxUtil {
  static byte[] apply(byte[] input) {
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
            mb.withCode(cb -> cb.return_());
            changed[0]++;
          } else mb.with(e);
        }));
    if (changed[0] != 1) throw new IllegalStateException("Expected one late BoxUtil GPU initializer");
    System.out.println("[Probe] BoxUtil 1.6.3 skip BoxConfigGUI.globalInitLater on no-GL backend");
    return out;
  }
}
