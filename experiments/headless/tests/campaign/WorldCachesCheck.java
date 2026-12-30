import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Check default cache placement, supplied sources and re-entry after generation. */
public final class WorldCachesCheck extends ClassLoader {
  private static final String SPECIAL = "unthemedweapons/procgen/GenSpecialCaches";
  private static final String MATH = "unthemedweapons/util/MathUtils";

  private Class<?> route(String name, Map<String, Integer> expected) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(this, name, source);
    if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null)
      throw new AssertionError(name);
    if (!name.equals(MATH)) {
      out = CampaignRandomCalls.audit(this, name, out);
      if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.audit(this, name, out) != null)
        throw new AssertionError("Cache observer routing " + name);
      long slots = cf.parse(out).methods().stream().flatMap(m -> m.code().stream()).flatMap(c -> c.elementStream())
          .filter(op -> op instanceof InvokeInstruction i && i.name().equalsString("traceCache")).count();
      if (slots != (name.equals(SPECIAL) ? 3 : 2)) throw new AssertionError("Cache observer count");
    }
    for (String site : List.of("direct", "generating")) {
      var counts = new TreeMap<String, Integer>();
      for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")
            && i.name().equalsString(site))
          counts.merge(m.methodName().stringValue(), 1, Integer::sum);
      if (!counts.equals(expected)) throw new AssertionError(name + " " + site + " " + counts);
    }
    return defineClass(null, out, 0, out.length);
  }

  private static Random stream(long seed, String key) {
    return SimulationRandomStream.named(SimulationRandomStream.mix(seed), key + "/direct");
  }

  private void weights(Class<?> fortified) throws Exception {
    var old = Global.getSector();
    var out = System.out;
    var trace = new java.io.ByteArrayOutputStream();
    var system = WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBaseName" -> "Basan";
      case "getTags" -> Set.of();
      case "hasTag" -> false;
      case "getStar" -> null;
      case "getCustomEntities", "getPlanets" -> List.of();
      default -> throw new AssertionError(m);
    });
    Global.setSector(WorldCheck.stub(com.fs.starfarer.api.campaign.SectorAPI.class, (p, m, a) -> {
      if (m.getName().equals("getStarSystems")) return List.of(system);
      throw new AssertionError(m);
    }));
    CampaignRandom.start(123456L);
    try {
      System.setOut(new java.io.PrintStream(trace));
      var random = new Random(8);
      for (int phase = 0; phase < 2; phase++) {
        if (phase == 1) CampaignRandom.enterReload();
        var picker = (com.fs.starfarer.api.util.WeightedRandomPicker<?>) fortified
            .getMethod("getSystemPicker", Random.class).invoke(null, random);
        if (picker.getItems().size() != 1 || picker.getItems().getFirst() != system || picker.getWeight(0) != .5f)
          throw new AssertionError("Changed cache weights");
        CampaignGenerators.traceCache(system, "addEnergyCache");
      }
      if (random.nextLong() != new Random(8).nextLong() || CampaignRandom.draws() != 0
          || trace.toString().lines().filter(s -> s.startsWith("[CacheWeight]")).count() != 1
          || !trace.toString().contains("[CacheWeight] n=1 index=0 weight=0.5 system=Basan")
          || trace.toString().lines().filter(s -> s.startsWith("[CachePick]")).count() != 1
          || !trace.toString().contains("[CachePick] n=1 index=1 type=addEnergyCache range=0 ring=0 system=Basan"))
        throw new AssertionError(trace.toString());
    } finally {
      System.setOut(out);
      CampaignRandom.finish(null);
      Global.setSector(old);
    }
  }

  private void run() throws Exception {
    weights(route("unthemedweapons/procgen/GenFortifiedCaches", Map.of("initialize", 2, "addCache", 4)));
    var system =
        route(SPECIAL, Map.of("getRandomSystem", 1, "addEnergyCache", 2, "addMissileCache", 3, "addBallisticCache", 3))
            .getDeclaredMethod("getRandomSystem", List.class);
    system.setAccessible(true);
    var math = route(MATH, Map.of("randBetween", 1, "randomPointInRing", 2));
    var range = math.getMethod("randBetween", float.class, float.class);
    var explicit = math.getMethod("randBetween", float.class, float.class, Random.class);
    var ring = math.getMethod("randomPointInRing", Vector2f.class, float.class, float.class);
    var candidates = new ArrayList<StarSystemAPI>();
    for (int i = 0; i < 61; i++) candidates.add(WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> null));
    var origin = new Vector2f(107f, -93f);
    for (long seed : List.of(123456L, 123457L)) {
      var systems =
          stream(seed, SPECIAL + ".getRandomSystem(Ljava/util/List;)Lcom/fs/starfarer/api/campaign/StarSystemAPI;");
      var ranges = stream(seed, MATH + ".randBetween(FF)F");
      var points =
          stream(seed, MATH + ".randomPointInRing(Lorg/lwjgl/util/vector/Vector2f;FF)Lorg/lwjgl/util/vector/Vector2f;");
      var supplied = new Random(710);
      var expected = new Random(710);
      var vanilla = new Random(111);
      var control = new Random(111);
      CampaignRandom.start(seed);
      try {
        for (int phase = 0; phase <= 2; phase++) {
          if (phase == 1) CampaignRandom.enterReload();
          if (phase == 2) CampaignRandom.enterSimulation();
          for (int i = 0; i < 128; i++) {
            Misc.random = vanilla;
            if (system.invoke(null, candidates) != candidates.get((phase == 0 ? systems : control).nextInt(61)))
              throw new AssertionError("Cache system");
            if ((float) range.invoke(null, 10f, 60f) != (phase == 0 ? ranges : control).nextFloat() * 50f + 10f)
              throw new AssertionError("Cache range");
            if ((float) explicit.invoke(null, 10f, 60f, supplied) != expected.nextFloat() * 50f + 10f)
              throw new AssertionError("Explicit source");
            var point = (Vector2f) ring.invoke(null, origin, 40f, 128f);
            Misc.random = phase == 0 ? points : control;
            var ref = unthemedweapons.util.MathUtils.randomPointInRing(origin, 40f, 128f);
            if (point.x != ref.x || point.y != ref.y) throw new AssertionError("Cache orbit");
          }
          if (vanilla.nextLong() != control.nextLong()) throw new AssertionError("Ambient source");
        }
      } finally {
        CampaignRandom.finish(null);
      }
    }
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean", "isDevMode" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(m);
    }));
    System.setProperty("traceCallers", "true");
    System.setProperty("traceUidCallbacks", "1");
    var original = Misc.random;
    try {
      new WorldCachesCheck().run();
    } finally {
      Misc.random = original;
    }
    System.out.println("PASS: Unthemed cache selection and geometry, explicit and late sources");
  }
}
