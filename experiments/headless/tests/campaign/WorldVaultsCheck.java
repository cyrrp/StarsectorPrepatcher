import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.*;

public final class WorldVaultsCheck extends ClassLoader {
  private static final String NAME = "data/kaysaar/aotd/vok/plugins/AoTDDataInserter";
  private static final String MEGA = "getMegastructureSystems(Ljava/util/List;)Ljava/util/List;";
  private static final List<String> TYPES = List.of("$aotd_pcf_cybermaze", "$aotd_pcf_tech_hunters",
      "$aotd_pcf_derelicts", "$aotd_pcf_mined_facility", "$aotd_pcf_void_signal");

  private Class<?> route() throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(NAME + ".class")) {
      source = file.readAllBytes();
    }
    var result = CampaignRandomCalls.apply(this, NAME, source);
    var cf = ClassFile.of();
    if (!cf.verify(result).isEmpty() || CampaignRandomCalls.apply(this, NAME, result) != null)
      throw new AssertionError(NAME);
    var model = cf.parse(result);
    var calls = new HashMap<String, Integer>();
    for (var m : model.methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom"))
        calls.merge(m.methodName().stringValue() + "/" + i.name().stringValue(), 1, Integer::sum);
    if (!calls.equals(Map.of("generatePreCollapseFacilities/shuffle", 1, "spawnVeilPlanet/shuffle", 1,
        "setIndustriesOnModdedPlanets/shuffle", 1, "assignGenericFacilities/direct", 2,
        "getMegastructureSystems/direct", 1)))
      throw new AssertionError(calls);
    // Keep the original iteration, shuffle and persistent list. Zero facilities
    // avoids creating entities in this isolated test of the discovery pass.
    var out = cf.transformClass(model, ClassTransform
        .transformingMethodBodies(m -> m.methodName().equalsString("generatePreCollapseFacilities"), (b, op) -> {
          if (op instanceof InvokeInstruction i && i.name().equalsString("getIntValue")) b.pop().iconst_0();
          else b.with(op);
        }));
    return defineClass(null, out, 0, out.length);
  }

  private static void compare(List<?> items, List<?> shuffled, Random reference) {
    var control = new ArrayList<>(items);
    Collections.shuffle(control, reference);
    if (shuffled.size() != items.size()) throw new AssertionError();
    for (int i = 0; i < items.size(); i++) if (shuffled.get(i) != control.get(i)) throw new AssertionError(i);
  }

  private static Random stream(String suffix) {
    return SimulationRandomStream.named(SimulationRandomStream.mix(128L), NAME + "." + suffix);
  }

  static void check() throws Exception {
    var type = new WorldVaultsCheck().route();
    var plugin = type.getConstructor().newInstance();
    var mega = type.getDeclaredMethod("getMegastructureSystems", List.class);
    mega.setAccessible(true);
    var data = new HashMap<String, Object>();
    var systems = new ArrayList<StarSystemAPI>();
    var copy = new ArrayList<StarSystemAPI>();
    var planets = new ArrayList<PlanetAPI>();
    var actual = new ArrayList<String>();
    for (int j = 0; j < 20; j++) {
      var id = "planet_" + j;
      var memory = WorldCheck.stub(MemoryAPI.class, (p, m, args) -> switch (m.getName()) {
        case "set" -> {
          actual.add(id + args[0]);
          yield null;
        }
        case "contains", "getBoolean" -> false;
        default -> throw new AssertionError(m);
      });
      var market = WorldCheck.stub(MarketAPI.class, (p, m, args) -> switch (m.getName()) {
        case "isPlanetConditionMarketOnly" -> true;
        case "getMemoryWithoutUpdate" -> memory;
        default -> throw new AssertionError(m);
      });
      var center = WorldCheck.stub(PlanetAPI.class, (p, m, args) -> null);
      var system = WorldCheck.stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
        case "getId", "getName" -> id;
        case "getStar", "getCenter" -> center;
        case "getCustomEntities", "getPlanets", "getTags" -> List.of();
        case "hasPulsar", "isNebula", "hasTag" -> false;
        default -> throw new AssertionError(m);
      });
      systems.add(system);
      planets.add(WorldCheck.stub(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
        case "getId", "getName" -> id;
        case "getStarSystem" -> system;
        case "getMemoryWithoutUpdate" -> memory;
        case "getMarket" -> market;
        case "hasCondition" -> true;
        default -> throw new AssertionError(m);
      }));
    }
    var old = Global.getSector();
    var oldRandom = Misc.random;
    var memory = WorldCheck.stub(MemoryAPI.class, (p, m, args) -> m.getName().equals("getBoolean") ? false : null);
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getPersistentData" -> data;
      case "getStarSystems" -> {
        copy.clear();
        copy.addAll(systems);
        yield copy;
      }
      case "getMemoryWithoutUpdate" -> memory;
      default -> throw new AssertionError(m);
    }));
    StarSystemGenerator.random.setSeed(11);
    Misc.random = new Random(12);
    CampaignRandom.start(128L);
    try {
      for (var method : List.of("generatePreCollapseFacilities", "spawnVeilPlanet")) {
        type.getMethod(method).invoke(plugin);
        compare(systems, copy, stream(method + "()V/shuffle"));
      }
      compare(systems, (List<?>) mega.invoke(plugin, systems), stream(MEGA + "/direct"));
      data.put("$preCollapseFacList", planets);
      type.getMethod("assignGenericFacilities").invoke(plugin);
      var control = stream("assignGenericFacilities()V/direct");
      Collections.shuffle(planets, control);
      var expected = new ArrayList<String>();
      for (var planet : planets.subList(0, 12)) expected.add(planet.getId() + TYPES.get(control.nextInt(5)));
      if (!actual.equals(expected) || StarSystemGenerator.random.nextLong() != new Random(11).nextLong()
          || Misc.random.nextLong() != new Random(12).nextLong())
        throw new AssertionError(actual);
    } finally {
      CampaignRandom.finish(null);
      Global.setSector(old);
      Misc.random = oldRandom;
    }
    System.out.println("PASS: Vaults of Knowledge system shuffles, stable ties, facility selection and event types");
  }
}
