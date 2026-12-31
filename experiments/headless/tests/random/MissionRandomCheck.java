import com.starsector.prepatcher.headless.compat.ModRandom;
import com.starsector.prepatcher.headless.compat.ModRandomCalls;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.Rc10RandomCalls;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Arrays;
import java.util.jar.JarFile;

/** Optional. Pass NeutrinoBootleg.jar and/or NeutrinoSleepyfish.jar without loading either mod. */
public final class MissionRandomCheck {
  private static void check(byte[] input, Rc10RandomCalls transformer, Class<?> runtime, int engine) {
    var cf = ClassFile.of();
    var before = cf.parse(input);
    String name = before.thisClass().asInternalName();
    var result = transformer.transformCombat(MissionRandomCheck.class.getClassLoader(), name, input);
    var after = result == null ? before : cf.parse(result);
    var errors = cf.verify(after);
    if (!errors.isEmpty()) throw new AssertionError(errors);
    var owner = runtime.describeConstable().orElseThrow();
    for (int k = 0; k < before.methods().size(); k++) {
      var source = before.methods().get(k);
      var original = (CodeAttribute) source.code().orElseThrow();
      var changed = (CodeAttribute) after.methods().get(k).code().orElseThrow();
      // Neutrino's package-private generateFleet takes the API and is called directly by defineMission.
      if (!source.methodName().equalsString("defineMission") && !source.methodName().equalsString("generateFleet")) {
        // Includes the new Random() stored in the base constructor.
        if (!Arrays.equals(original.codeArray(), changed.codeArray()))
          throw new AssertionError(name + "." + source.methodName());
        continue;
      }
      int draws = 0, seeds = 0;
      for (var e : original) {
        if (!(e instanceof InvokeInstruction i)) continue;
        if (i.owner().asInternalName().equals("java/lang/Math") && i.name().equalsString("random")) draws++;
        if (i.owner().asInternalName().equals("java/util/Random") && i.name().equalsString("<init>")
            && i.type().equalsString("()V")) seeds++;
      }
      CodeElement previous = null;
      for (var e : changed) {
        if (e instanceof InvokeInstruction i && i.owner().asSymbol().equals(owner)
            && (i.name().equalsString("draw") || i.name().equalsString("nextSeed"))) {
          if (!(previous instanceof ConstantInstruction c) || !c.constantValue().equals(engine))
            throw new AssertionError(name + " wrong channel");
          if (i.name().equalsString("draw")) draws--;
          else seeds--;
        }
        previous = e;
      }
      if (draws != 0 || seeds != 0) throw new AssertionError(name + " missing draws=" + draws + " seeds=" + seeds);
    }
  }

  public static void main(String[] args) throws Exception {
    int checked = 0;
    for (var path : args) try (var jar = new JarFile(path)) {
      for (var entry : jar.stream().filter(e -> e.getName().contains("/data/missions/")
          && e.getName().endsWith(".class")).toList()) {
        try (var stream = jar.getInputStream(entry)) {
          var input = stream.readAllBytes();
          check(input, new Rc10RandomCalls(), CombatRandom.class, CombatRandom.Domain.ENGINE.ordinal());
          check(input, new ModRandomCalls(), ModRandom.class, ModRandom.Domain.ENGINE.ordinal());
          checked++;
        }
      }
    }
    if (checked == 0) throw new AssertionError("Expected Neutrino missions outside data/missions/");
    System.out.println("Neutrino mission classes checked in core and compat: " + checked);
  }
}
