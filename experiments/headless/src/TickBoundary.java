import com.starsector.prepatcher.headless.compat.MagicHud;
import com.starsector.prepatcher.headless.core.ShipRegistration;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;

/** Ship registration is required with or without a HUD. */
public final class TickBoundary {
  static Throwable failure;

  public static byte[] apply(String name, byte[] input) {
    if (name == null) return null;
    try {
      boolean engine = ShipRegistration.TARGET.equals(name);
      if (engine) input = ShipRegistration.apply(input);
      if (!Boolean.getBoolean("noHudChecks")) return engine ? input : null;
      var out = engine ? dropKey(input) : MagicHud.apply(name, input);
      if (out != null)
        System.out.printf("[Probe] disabled %s in %s%n", engine ? "unused M-key read" : "MagicUI status bar", name);
      return out;
    } catch (Throwable problem) {
      failure = problem;
      problem.printStackTrace();
      return null;
    }
  }

  private static byte[] dropKey(byte[] input) {
    var cf = ClassFile.of();
    int[] n = {0};
    // The M-key query whose return value is immediately popped has no consumer.
    // Keep both queries in developer tools, which are guarded by real branches.
    var dropUnusedKey =
        ClassTransform.transformingMethods(m -> m.methodName().equalsString("advance"), (mb, el) -> {
          if (!(el instanceof CodeModel code)) {
            mb.with(el);
            return;
          }
          var list = code.elementList();
          int at = -1;
          for (int i = 1; i + 1 < list.size(); i++) {
            if (list.get(i - 1) instanceof ConstantInstruction k && Integer.valueOf(50).equals(k.constantValue())
                && list.get(i) instanceof InvokeInstruction v && v.opcode() == Opcode.INVOKESTATIC
                && v.owner().asInternalName().equals("org/lwjgl/input/Keyboard")
                && v.name().equalsString("isKeyDown") && v.type().equalsString("(I)Z")
                && list.get(i + 1) instanceof Instruction op && op.opcode() == Opcode.POP) {
              at = i;
              n[0]++;
            }
          }
          if (at == -1) {
            mb.with(el);
            return;
          }
          int pos = at;
          mb.withCode(b -> {
            for (int i = 0; i < list.size(); i++) if (i < pos - 1 || i > pos + 1) b.with(list.get(i));
          });
        });
    byte[] out = cf.transformClass(cf.parse(input), dropUnusedKey);
    if (n[0] != 1) throw new IllegalStateException("Expected one unused M-key read");
    return out;
  }
}
