import data.scripts.combat.hydrofoil.gunfx.PreComputedCoords;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.*;
import java.util.jar.JarFile;

/** Check the actual Hydrofoil table definitions and run their constructors in both orders. */
final class CoordsCheck {
  private record Params(int size, float radius, float minSize, float region, float delay) {
    int sample() {
      var c = new PreComputedCoords(size, radius, minSize, region, delay);
      c.next();
      c.refresh(1);
      return Arrays.deepHashCode(new Object[]{c.xArray, c.yArray, c.rArray, c.sqArray, c.thetaArray, c.rotArray,
          c.spinArray, c.regionXArray, c.regionYArray, c.sizeArray, c.delayArray, c.sortedIndex});
    }
  }

  private static List<Params> tables(String path) throws Exception {
    String owner = PreComputedCoords.class.getName().replace('.', '/');
    var result = new ArrayList<Params>();
    try (var jar = new JarFile(path)) {
      for (var entry : jar.stream().filter(e -> e.getName().endsWith(".class")).toList()) {
        var model = ClassFile.of().parse(jar.getInputStream(entry).readAllBytes());
        for (var method : model.methods()) {
          if (method.code().isEmpty()) continue;
          var code = method.code().get().elementStream().filter(Instruction.class::isInstance).toList();
          for (int i = 0; i < code.size(); i++) {
            if (!(code.get(i) instanceof InvokeInstruction call) || !call.owner().asInternalName().equals(owner)
                || !call.name().equalsString("<init>"))
              continue;
            RandomChecks.require(method.methodName().equalsString("<clinit>") && call.type().equalsString("(IFFFF)V"));
            var args =
                code.subList(i - 5, i).stream().map(c -> (Number) ((ConstantInstruction) c).constantValue()).toList();
            result.add(new Params(args.get(0).intValue(), args.get(1).floatValue(), args.get(2).floatValue(),
                args.get(3).floatValue(), args.get(4).floatValue()));
          }
        }
      }
    }
    RandomChecks.require(result.size() == 10 && new HashSet<>(result).size() == result.size());
    return result;
  }

  private static Map<Params, Integer> run(long seed, List<Params> tables) {
    SimulationRandom.start(seed);
    var result = new HashMap<Params, Integer>();
    long before = SimulationRandom.fingerprint();
    for (var params : tables) result.put(params, params.sample());
    RandomChecks.require(before == SimulationRandom.fingerprint() && new HashSet<>(result.values()).size() == 10);
    SimulationRandom.report();
    return result;
  }

  static void run(String path) throws Exception {
    var tables = tables(path);
    tables.getFirst().sample(); // Loading outside the battle must still work.
    var first = run(42, tables);
    RandomChecks.require(first.equals(run(42, tables.reversed())));
    var other = run(43, tables);
    for (var params : tables) RandomChecks.require(!first.get(params).equals(other.get(params)));
  }
}
