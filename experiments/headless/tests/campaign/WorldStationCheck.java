import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.terrain.AsteroidBeltTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.BaseRingTerrain;
import java.util.*;
import wfpasm.Settings;
import static wfpasm.Settings.FLOATSETTINGS.*;

final class WorldStationCheck {
  private static MemoryAPI memory() {
    var entries = new HashMap<Object, Object>();
    return WorldCheck.stub(MemoryAPI.class, (p, m, args) -> switch (m.getName()) {
      case "contains" -> entries.containsKey(args[0]);
      case "getBoolean" -> Boolean.TRUE.equals(entries.get(args[0]));
      case "set" -> entries.put(args[0], args[1]);
      case "get" -> entries.get(args[0]);
      default -> throw new AssertionError(m);
    });
  }

  private static List<Object> run(Class<?> type, long seed) throws Exception {
    var result = new ArrayList<Object>();
    BaseRingTerrain plugin = new AsteroidBeltTerrainPlugin();
    plugin.params = new BaseRingTerrain.RingParams(400f, 1600f, null);
    var terrain = WorldCheck.stub(CampaignTerrainAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getPlugin" -> plugin;
      case "getName" -> "Belt";
      default -> throw new AssertionError(m);
    });
    var system = WorldCheck.stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "isHyperspace" -> false;
      case "getTerrainCopy" -> List.of(terrain);
      case "getName" -> "System";
      case "addCustomEntity" -> {
        var store = memory();
        String id = (String) args[2];
        yield WorldCheck.stub(CustomCampaignEntityAPI.class, (token, call, in) -> switch (call.getName()) {
          case "getName" -> id;
          case "getMemoryWithoutUpdate" -> store;
          case "getDetectedRangeMod" -> new StatBonus();
          case "setDiscoverable", "setSensorProfile" -> null;
          case "setCircularOrbit" -> {
            if (in[0] != terrain) throw new AssertionError("Wrong belt");
            result.add(List.of(id, store.get("$salvageSeed"), in[1], in[2], in[3]));
            yield null;
          }
          default -> throw new AssertionError(call);
        });
      }
      default -> throw new AssertionError(m);
    });
    var sectorMemory = memory();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getStarSystems" -> Collections.nCopies(64, system);
      case "getMemoryWithoutUpdate" -> sectorMemory;
      default -> throw new AssertionError(m);
    }));
    CampaignRandom.start(seed);
    try {
      var generate = type.getMethod("generateIfNeeded");
      generate.invoke(null);
      generate.invoke(null); // Existing generated flag must still prevent a second pass.
    } finally {
      CampaignRandom.finish(null);
      Global.setSector(null);
    }
    return result;
  }

  static void check() throws Exception {
    var type = new WorldCheck().route("wfpasm.stations.StationGenerator");
    var old = new HashMap<>(Settings.floats);
    try {
      Settings.floats.put(stationRefineryChancePerSystem, .15f);
      Settings.floats.put(stationFuelChancePerSystem, .10f);
      Settings.floats.put(stationBrokenChance, 1f);
      Settings.floats.put(stationDefenderChance, 0f);
      Settings.floats.put(stationDetectionRange, 1000f);
      for (long seed : List.of(123456L, 123457L)) {
        var source = SimulationRandomStream.named(SimulationRandomStream.mix(seed),
            "wfpasm/stations/StationGenerator.generateIfNeeded()V/new");
        var rng = new Random(source.nextLong());
        var expected = new ArrayList<Object>();
        for (int i = 0; i < 64; i++) for (String id : List.of("refinery", "fuel")) {
          if (rng.nextFloat() >= (id.equals("refinery") ? .15f : .10f)) continue;
          rng.nextFloat(); // broken
          rng.nextFloat(); // weighted terrain
          float radius = 1600f + (rng.nextFloat() - .5f) * 400f * .5f;
          long salvage = rng.nextLong();
          rng.nextFloat(); // defenders
          expected.add(List.of("wfpasm_" + id + "_station_broken", salvage, rng.nextFloat() * 360f, radius, 80f));
        }
        if (expected.isEmpty() || !expected.equals(run(type, seed))) throw new AssertionError(seed);
      }
    } finally {
      Settings.floats.clear();
      Settings.floats.putAll(old);
    }
    System.out.println("PASS: mining station counts, exact salvage seeds and orbits, once per sector");
  }
}
