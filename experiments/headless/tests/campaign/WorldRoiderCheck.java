import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.compat.ModCampaignRandomCalls;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import org.lwjgl.util.vector.Vector2f;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.util.*;

public final class WorldRoiderCheck extends ClassLoader {
  private static final String HELPER = "roiderUnion/helpers/Helper";
  private static final String NAMES = "roiderUnion/nomads/NomadsNameKeeper";
  private static final String SYSTEMS = "roiderUnion/nomads/NomadsHelper";

  private byte[] bytes(String name) throws Exception {
    try (var file = getResourceAsStream(name + ".class")) {
      return file.readAllBytes();
    }
  }

  private Class<?> route(String name, String... sites) throws Exception {
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(this, name, bytes(name));
    if (!cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null) throw new AssertionError(name);
    var left = new HashSet<>(List.of(sites));
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")
          && (!i.name().equalsString("direct") || !left.remove(m.methodName().stringValue())))
        throw new AssertionError(m.methodName());
    if (!left.isEmpty()) throw new AssertionError(left);
    if (name.equals(SYSTEMS)) out = cf.transformClass(cf.parse(out), ClassTransform
        .transformingMethodBodies(m -> m.methodName().equalsString("pickSystemForRoiderBase"), (b, op) -> {
          if (op instanceof InvokeInstruction i && i.name().equalsString("getLocations"))
            b.invokestatic(java.lang.constant.ClassDesc.of("WorldRoiderCheck"), "getLocations", i.typeSymbol());
          else b.with(op);
        }));
    return defineClass(null, out, 0, out.length);
  }

  // Stop at the RC10 location finder. The real selection code must share one
  // stream between each location check and its two weighted candidate pools.
  private static Random expected;
  public static WeightedRandomPicker<?> getLocations(Random source, StarSystemAPI system, Set<?> blocked, float radius,
      LinkedHashMap<?, ?> weights) {
    if (radius != 200f || source.nextLong() != expected.nextLong()) throw new AssertionError();
    var result = new WeightedRandomPicker<StarSystemAPI>(source);
    result.add(system);
    return result;
  }

  private static StarSystemAPI system(float x) {
    var anchor = WorldCheck.stub(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getLocationInHyperspace" -> new Vector2f(x, 0);
      case "getMemoryWithoutUpdate" -> null;
      default -> throw new AssertionError(m);
    });
    return WorldCheck.stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getStar", "getCenter", "getHyperspaceAnchor" -> anchor;
      case "getJumpPoints" -> List.of(anchor);
      case "getLastPlayerVisitTimestamp" -> 0L;
      case "isProcgen" -> true;
      case "hasPulsar", "hasTag" -> false;
      case "getType", "getDoNotShowIntelFromThisLocationOnMap" -> null;
      case "getLocation" -> new Vector2f(x, 0);
      default -> throw new AssertionError(m);
    });
  }

  private static void bases(Class<?> systems) throws Exception {
    var choose = systems.getMethod("pickSystemForRoiderBase");
    var helper = systems.getField("INSTANCE").get(null);
    var all = new ArrayList<StarSystemAPI>();
    var sector = Global.getSector();
    var economy = WorldCheck.stub(EconomyAPI.class, (p, m, args) -> List.of());
    var clock = WorldCheck.stub(CampaignClockAPI.class, (p, m, args) -> 90f);
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getStarSystems" -> all;
      case "getPlayerFleet" -> null;
      case "getEconomy" -> economy;
      case "getClock" -> clock;
      default -> throw new AssertionError(m);
    }));
    expected = SimulationRandomStream.named(SimulationRandomStream.mix(123456L),
        SYSTEMS + ".pickSystemForRoiderBase()Lcom/fs/starfarer/api/campaign/StarSystemAPI;/direct");
    try {
      if (choose.invoke(helper) != null) throw new AssertionError();
      // The first half exercises the distant fallback. Local candidates take
      // precedence in the second half. Each pair has inverse-distance weights 2:1.
      all.add(system(72000f));
      all.add(system(144000f));
      for (int i = 0; i < 128; i++) {
        if (i == 64) {
          all.add(system(18000f));
          all.add(system(36000f));
        }
        var result = choose.invoke(helper);
        int pool = i < 64 ? 0 : 2;
        if (result != all.get(pool + (expected.nextFloat() * 3f < 2f ? 0 : 1))) throw new AssertionError(i);
      }
    } finally {
      Global.setSector(sector);
      expected = null;
    }
  }

  private void standalone() throws Exception {
    var runtime = java.lang.constant.ClassDesc.of("com.starsector.prepatcher.headless.compat.ModCampaignRandom");
    var calls = new ModCampaignRandomCalls(runtime);
    var out = calls.transform(this, SYSTEMS, null, null, bytes(SYSTEMS));
    calls.check();
    if (out == null || calls.transform(this, SYSTEMS, null, null, out) != null)
      throw new AssertionError("Missing or repeated standalone Roider route");
    calls.check();
    int direct = 0;
    for (var method : ClassFile.of().parse(out).methods()) if (method.code().isPresent())
      for (var e : method.code().get()) if (e instanceof InvokeInstruction i) {
        if (i.owner().asSymbol().equals(runtime) && i.name().equalsString("direct")) direct++;
        if (i.owner().asInternalName().equals("CampaignGenerators") || i.owner().asInternalName().equals("CampaignRandom"))
          throw new AssertionError("CLI dependency in standalone route");
      }
    if (direct != 1) throw new AssertionError("Expected one Roider binding");
  }

  static void check() throws Exception {
    var loader = new WorldRoiderCheck();
    loader.standalone();
    if (CampaignRandomCalls.apply(loader, HELPER, loader.bytes(HELPER)) != null) throw new AssertionError();
    var names = loader.route(NAMES, "pickPrefix", "pickPostfix", "pickSuffixType", "pickSuffix");
    var systems = loader.route(SYSTEMS, "pickSystemForRoiderBase");
    var instance = names.getField("INSTANCE").get(null);
    var type = names.getDeclaredMethod("pickSuffixType");
    type.setAccessible(true);
    var suffix = names.getDeclaredMethod("pickSuffix", type.getReturnType(), int.class);
    suffix.setAccessible(true);
    var number = type.getReturnType().getField("NUMBER").get(null);
    var values = SimulationRandomStream.named(SimulationRandomStream.mix(123456L),
        NAMES + ".pickSuffix(L" + NAMES + "$Suffix;I)Ljava/lang/String;/direct");
    var choices = SimulationRandomStream.named(SimulationRandomStream.mix(123456L),
        NAMES + ".pickSuffixType()L" + NAMES + "$Suffix;/direct");
    var original = Misc.random;
    var control = new Random(992);
    Misc.random = new Random(992);
    try {
      CampaignRandom.start(123456L);
      try {
        bases(systems);
        for (int i = 0; i < 128; i++) {
          var draw = choices.nextFloat() * 120f;
          String name = draw < 100f ? "NONE" : draw < 110f ? "NUMERAL" : "NUMBER";
          if (!name.equals(type.invoke(instance).toString())) throw new AssertionError(i);
          if (!Integer.toString(values.nextInt(127) + 2).equals(suffix.invoke(instance, number, 127)))
            throw new AssertionError(i);
        }
      } finally {
        CampaignRandom.finish(null);
      }
      if (!Integer.toString(control.nextInt(127) + 2).equals(suffix.invoke(instance, number, 127))
          || control.nextLong() != Misc.random.nextLong())
        throw new AssertionError();
    } finally {
      Misc.random = original;
    }
    System.out.println("PASS: Roider Union near and far base pools, suffix weights and inactive source");
  }
}
