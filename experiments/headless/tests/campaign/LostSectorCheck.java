import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.fleets.FleetParamsV3;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.reflect.Proxy;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;

final class LostSectorCheck extends ClassLoader {
  private static final String UTILS = "lostsector/util/MiscLS";
  private static final String ADD = UTILS + ".addDormant(Lcom/fs/starfarer/api/campaign/SectorEntityToken;"
      + "Ljava/lang/String;FFFFFFII)Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
  private static final String LAZY = "org/lazywizard/lazylib/MathUtils";
  private static final String FROST = "lostsector/world/systems/frost/Frost";
  private static final String CACHE = "lostsector/world/systems/cache/Cache";
  private static final String LOC = CACHE + ".createCacheLoc(FFF)Lorg/lwjgl/util/vector/Vector2f;";
  private static final String STORY = "lostsector/campaign/procgen/EnvironmentalStorytelling";

  private static void require(boolean value) {
    if (!value) throw new AssertionError();
  }

  private byte[] route(String name, int draws, int seeds) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var out = CampaignRandomCalls.apply(this, name, source);
    var cf = ClassFile.of();
    if (out == null || !cf.verify(out).isEmpty()) throw new AssertionError(name);
    int ranges = name.equals(LAZY) ? 3 : 0;
    for (var m : cf.parse(out).methods()) {
      if (m.code().isEmpty()) continue;
      for (var e : m.code().get()) {
        if (!(e instanceof InvokeInstruction i) || !i.owner().asInternalName().equals("CampaignRandom")) continue;
        require(!m.methodName().equalsString("<clinit>"));
        if (i.name().equalsString("nextSeed")) seeds--;
        if (i.name().equalsString("draw")) draws--;
        if (i.name().equalsString("lazy")) {
          require(m.methodName().equalsString("getRandomNumberInRange"));
          ranges--;
        }
      }
    }
    if (draws != 0 || seeds != 0 || ranges != 0)
      throw new AssertionError(name + " draws=" + draws + " seeds=" + seeds + " ranges=" + ranges);
    return out;
  }

  // Keep the installed addDormant body up to FleetFactory. Return the actual parameters
  // instead of creating a fleet. Supply the mod's fleet-size multiplier without LunaLib.
  private Class<?> parameters(byte[] utils) {
    var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    var m = cf.parse(utils).methods().stream().filter(
        method -> method.methodName().equalsString("addDormant") && method.methodTypeSymbol().parameterCount() == 10)
        .findFirst().orElseThrow();
    var type = m.methodTypeSymbol().changeReturnType(FleetParamsV3.class.describeConstable().orElseThrow());
    var code = cf.build(ClassDesc.of("FleetSetup"), c -> c.withMethod("params", type,
        ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC, b -> b.transformCode(m.code().orElseThrow(), new CodeTransform() {
          boolean done;
          @Override
          public void accept(CodeBuilder out, CodeElement e) {
            if (done) return;
            if (e instanceof InvokeInstruction i && i.name().equalsString("getScriptedFleetSizeMult")) out.fconst_1();
            else if (e instanceof InvokeInstruction i && i.name().equalsString("createFleet")) {
              out.areturn();
              done = true;
            } else out.with(e);
          }
        })));
    return defineClass("FleetSetup", code, 0, code.length);
  }

  private void run() throws Exception {
    route("lostsector/ModPlugin", 0, 2);
    route("lostsector/campaign/fleets/bounties/MothershipSpawner", 0, 2);
    route("lostsector/campaign/procgen/EnigmaBaseSpawner", 0, 3);
    route("lostsector/campaign/procgen/DormantSpawner", 0, 4);
    route(STORY, 5, 10);
    var cacheBytes = route(CACHE, 1, 0);
    var cache = defineClass(null, cacheBytes, 0, cacheBytes.length).getDeclaredMethod("createCacheLoc", float.class,
        float.class, float.class);
    cache.setAccessible(true);
    route("lostsector/world/systems/outpost/Outpost", 3, 0);
    var math = route(LAZY, 0, 0);
    var mathClass = defineClass(LAZY.replace('/', '.'), math, 0, math.length);
    var params = parameters(route(UTILS, 4, 1)).getDeclaredMethods()[0];
    var frost = route(FROST, 13, 3);
    var placement =
        defineClass(null, frost, 0, frost.length).getMethod("pickLocation", SectorAPI.class, StarSystemAPI.class);
    var origin = new Vector2f(56000f, 0f);
    var token = Proxy.newProxyInstance(this, new Class<?>[]{SectorEntityToken.class},
        (p, method, args) -> method.getName().equals("getLocationInHyperspace") ? origin : null);
    var point = new Vector2f();
    var system = Proxy.newProxyInstance(this, new Class<?>[]{StarSystemAPI.class},
        (p, method, args) -> switch (method.getName()) {
          case "getLocation" -> point;
          case "getMaxRadiusInHyperspace" -> 0f;
          case "getHyperspaceAnchor" -> token;
          case "hasTag" -> false;
          default -> throw new AssertionError(method);
        });
    var sector = (SectorAPI) Proxy.newProxyInstance(this, new Class<?>[]{SectorAPI.class},
        (p, method, args) -> method.getName().equals("getStarSystems") ? List.of(system) : List.of());
    var source = (java.util.Random) mathClass.getMethod("getRandom").invoke(null);
    source.setSeed(111L);
    var reference = new java.util.Random(111L);
    placement.invoke(null, sector, system);
    var off = new Vector2f(33000f + 7000f * reference.nextFloat(), 0f);
    org.lazywizard.lazylib.VectorUtils.rotate(off, reference.nextInt(361), off);
    require(point.equals(off) && source.nextLong() == reference.nextLong());
    for (long seed : List.of(123456L, 123457L)) {
      CampaignRandom.start(seed);
      Global.setSector(sector);
      try {
        long phase = SimulationRandomStream.mix(seed);
        var draws = SimulationRandomStream.named(phase, ADD + "/draw");
        var radii = SimulationRandomStream.named(phase, LAZY + ".getRandomNumberInRange(FF)F/direct@FleetSetup.params");
        require(CampaignRandom.lazyDraws("(FF)F") == 0 && CampaignRandom.lazyDraws("(II)I") == 0);
        int qualityRolls = 0;
        for (int i = 0; i < 8; i++) {
          var value = (FleetParamsV3) params.invoke(null, token, "enigma", 5f, 100f, .5f, .25f, .75f, 0f, 0, 0);
          radii.nextFloat();
          if (draws.nextDouble() < .5) {
            qualityRolls++;
            require(value.qualityOverride == .25f + .5f * radii.nextFloat());
          } else require(value.qualityOverride == 1f);
          draws.nextDouble();
          require(value.averageSMods == null);
        }
        require(qualityRolls > 0 && qualityRolls < 8);
        require(CampaignRandom.lazyDraws("(FF)F") == 8 + qualityRolls);
        var radius = SimulationRandomStream.named(phase,
            LAZY + ".getRandomNumberInRange(FF)F/direct@lostsector.world.systems.frost.Frost.pickLocation");
        var angles = SimulationRandomStream.named(phase,
            LAZY + ".getRandomNumberInRange(II)I/direct@lostsector.world.systems.frost.Frost.pickLocation");
        placement.invoke(null, sector, system);
        var expected = new Vector2f(33000f + 7000f * radius.nextFloat(), 0f);
        org.lazywizard.lazylib.VectorUtils.rotate(expected, angles.nextInt(361), expected);
        require(point.equals(expected));
        var cacheRadius = SimulationRandomStream.named(phase,
            LAZY + ".getRandomNumberInRange(FF)F/direct@lostsector.world.systems.cache.Cache.createCacheLoc");
        var cacheAngle = SimulationRandomStream.named(phase, LOC + "/draw");
        float distance = cacheRadius.nextFloat() * (10000f - 10000f / 3f) + 10000f / 3f;
        var location = org.lazywizard.lazylib.MathUtils.getPointOnCircumference(origin, distance,
            (float) cacheAngle.nextDouble() * 360f);
        require(cache.invoke(null, 0f, 100000f, 10000f).equals(location));
        require(CampaignRandom.lazyDraws("(FF)F") == 10 + qualityRolls && CampaignRandom.lazyDraws("(II)I") == 1);
      } finally {
        Global.setSector(null);
        CampaignRandom.finish(null);
      }
    }
    System.out.println("PASS: Lost.Sector dormant quality, Frost and cache placement with isolated LazyLib draws");
  }

  static void check() throws Exception {
    new LostSectorCheck().run();
  }
}
