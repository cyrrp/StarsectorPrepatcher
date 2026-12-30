import java.lang.classfile.*;
import java.util.Map;

/** CMUtils 0.4.1. Only remove GPU setup, drawing and deletion, not particle.advance. */
final class NoGpuCmu {
  static byte[] apply(byte[] input) {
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
    System.out.println("[Probe] CMUtils BaseRenderPlugin no GPU lifecycle");
    return out;
  }
}
