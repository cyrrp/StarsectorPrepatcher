import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator.EntityLocation;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.util.*;

public final class TahlanCheck extends ClassLoader {
  private static long first;
  private static boolean supplied;
  @SuppressWarnings("serial")
  private static final class Reached extends RuntimeException {}

  public static StarSystemAPI system(List<?> ids, List<?> tags, SectorAPI sector) {
    if (supplied) return null;
    supplied = true;
    return (StarSystemAPI) Proxy.newProxyInstance(TahlanCheck.class.getClassLoader(),
        new Class<?>[]{StarSystemAPI.class}, (p, method, args) -> {
          if (method.getName().equals("getId")) return "fixture";
          throw new AssertionError(method);
        });
  }

  public static WeightedRandomPicker<EntityLocation> locations(Random source, StarSystemAPI system, float radius,
      LinkedHashMap<?, ?> weights) {
    first = source.nextLong();
    var result = new WeightedRandomPicker<EntityLocation>(source);
    result.add(new EntityLocation());
    return result;
  }

  public static void stop() {
    throw new Reached();
  }

  // Supply one candidate and a real picker. Stop after the first wreck's rolls,
  // before recording the Traum location in sector memory or adding a wreck.
  private void run(String kind, int draws) throws Exception {
    String name = "org/niatahl/tahlan/campaign/" + kind + "SpawnScript";
    String method = "spawn" + kind;
    String key = name + "." + method + "(Lcom/fs/starfarer/api/campaign/SectorAPI;)V";
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of();
    var routed = CampaignRandomCalls.apply(this, name, source);
    if (routed == null || !cf.verify(routed).isEmpty()) throw new AssertionError(kind);
    var here = ClassDesc.of("TahlanCheck");
    var fixture = cf.transformClass(cf.parse(routed),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString(method), (b, e) -> {
          if (e instanceof InvokeInstruction i) {
            if (i.name().equalsString("getRandomSystemWithBlacklist")) {
              b.invokestatic(here, "system", i.typeSymbol());
              return;
            }
            if (i.name().equalsString("getLocations")) {
              b.invokestatic(here, "locations", i.typeSymbol());
              return;
            }
            if (i.name().equalsString("addDerelict")) b.invokestatic(here, "stop", MethodTypeDesc.ofDescriptor("()V"));
          }
          b.with(e);
        }));
    var spawn = defineClass(null, fixture, 0, fixture.length).getMethod(method, SectorAPI.class);
    long phase = SimulationRandomStream.mix(123456L);
    var seeds = SimulationRandomStream.named(phase, key + "/new");
    var choices = SimulationRandomStream.named(phase, key + "/draw");
    int wrecks = 0;
    for (int n = 0; n < 32; n++) {
      supplied = false;
      boolean spawned = false;
      try {
        spawn.invoke(null, new Object[]{null});
      } catch (java.lang.reflect.InvocationTargetException e) {
        if (!(e.getCause() instanceof Reached)) throw e;
        spawned = true;
        wrecks++;
      }
      if (first != new Random(seeds.nextLong()).nextLong()) throw new AssertionError(kind + " seed");
      if (draws == 0) {
        if (!spawned) throw new AssertionError("Missing Halbmond");
      } else {
        choices.nextDouble();
        double second = choices.nextDouble(), third = choices.nextDouble();
        boolean expected = kind.equals("Derelicts") ? third > .6f : second > .5;
        if (spawned != expected) throw new AssertionError(kind + " choices");
      }
    }
    if (draws > 0 && (wrecks == 0 || wrecks == 32)) throw new AssertionError("Missing spawn branch");
  }

  static void check() throws Exception {
    CampaignRandom.start(123456L);
    try {
      var loader = new TahlanCheck();
      loader.run("Halbmond", 0);
      loader.run("Derelicts", 3);
      loader.run("Lostech", 3);
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: Tahlan locations and first wreck choices for all three spawn scripts");
  }
}
