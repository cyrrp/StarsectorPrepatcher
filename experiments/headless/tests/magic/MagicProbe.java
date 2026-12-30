import com.starsector.prepatcher.headless.compat.MagicHud;
import com.starsector.prepatcher.headless.compat.MagicWeave;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import java.util.Random;

/** Identical draw counter for the two real random consumers in all three test runs. */
public class MagicProbe implements ClassFileTransformer {
  static int draws;
  static Throwable failure;
  private static boolean detach;
  private static final Random random = new Random(737);

  public static double draw() {
    draws++;
    return random.nextDouble();
  }

  public static void premain(String mode, Instrumentation inst) {
    detach = !mode.equals("original");
    inst.addTransformer(new MagicProbe());
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null) return null;
    if (!name.equals("org/magiclib/util/MagicFakeBeam") && !name.equals("com/fs/starfarer/api/util/IntervalUtil"))
      try {
        if (name.endsWith("MagicUIInternal$Companion")) return MagicHud.apply(name, input);
        return detach ? MagicWeave.apply(name, input) : null;
      } catch (Exception | LinkageError error) {
        failure = error;
        return null;
      }
    var cf = ClassFile.of();
    return cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies((b, e) -> {
      if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/lang/Math")
          && i.name().equalsString("random"))
        b.invokestatic(ClassDesc.of("MagicProbe"), "draw", i.typeSymbol());
      else b.with(e);
    }));
  }
}
