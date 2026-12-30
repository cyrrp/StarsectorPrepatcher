import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.instrument.*;
import java.security.ProtectionDomain;

/** Optional native controls, applied to the output of SimulationRandomCalls.
 */
public final class Isolate implements ClassFileTransformer {
  static boolean skyInstalled, jitterInstalled;
  static final String SKY = "com/fs/starfarer/combat/oo0" + "O".repeat(253);
  static final String JITTER = "com/fs/starfarer/renderers/JitterRenderer";

  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    boolean sky = NativeTest.split && SKY.equals(name);
    if (!sky && !(NativeTest.jitter && JITTER.equals(name))) return null;
    try {
      var cf = ScriptHierarchy.reader(loader);
      int[] draws = {0}, seeds = {0};
      var result = cf.transformClass(cf.parse(input),
          ClassTransform.transformingMethodBodies(
              m -> sky ? m.methodName().equalsString("super")
                  : m.methodName().equalsString("updateSeed") || m.methodName().equalsString("renderWithJitter"),
              (b, e) -> {
                if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                    && i.owner().asInternalName().equals("SimulationRandom")) {
                  if (i.name().equalsString("draw") && i.type().equalsString("(I)D")) {
                    draws[0]++;
                    b.invokestatic(NativeAgent.HERE, sky ? "star" : "noise", i.typeSymbol());
                    return;
                  }
                  if (!sky && i.name().equalsString("gameSeed") && i.type().equalsString("(JI)J")) {
                    seeds[0]++;
                    b.invokestatic(NativeAgent.HERE, "noiseSeed", i.typeSymbol());
                    return;
                  }
                }
                b.with(e);
              }));
      if (draws[0] != (sky ? 8 : 2) || seeds[0] != (sky ? 0 : 1))
        throw new IllegalStateException("Unexpected RC10 visual RNG sites in " + name);
      if (sky) skyInstalled = true;
      else jitterInstalled = true;
      return result;
    } catch (Throwable t) {
      NativeAgent.issue = t;
      t.printStackTrace();
      return null;
    }
  }
}
