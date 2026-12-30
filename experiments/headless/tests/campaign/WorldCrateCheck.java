import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.Misc;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;

public final class WorldCrateCheck {
  private static final String NAME = "kaysaar/uaf/campaign/crates/UAFCratesManager";
  private static final String SITE = NAME + ".generateCrates()V";

  static void check() throws Exception {
    var generate = new WorldCheck().route(NAME.replace('/', '.')).getMethod("generateCrates");
    var geometry = new IdentityHashMap<OrbitAPI, List<Object>>();
    var positions = new ArrayList<List<Object>>();
    var factory = Global.getFactory();
    var systems = new ArrayList<StarSystemAPI>();
    var placed = new ArrayList<Integer>();
    var pool = new ArrayList<Integer>();
    var item = WorldCheck.stub(CustomCampaignEntityAPI.class, (p, m, a) -> {
      if (m.getName().equals("setOrbit")) positions.add(geometry.get(a[0]));
      return null;
    });
    var tags = List.of("theme_ruins_main", "theme_remnant", "theme_derelict", "other");
    for (int id = 0; id < 48; id++) {
      int system = id;
      if (id % 4 != 3) pool.add(id);
      var star = WorldCheck.stub(PlanetAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getRadius" -> 200f + system;
        case "getLocation" -> new Vector2f();
        case "getContainingLocation" -> systems.get(system);
        default -> throw new AssertionError(m);
      });
      systems.add(WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getType" -> StarSystemGenerator.StarSystemType.SINGLE;
        case "getCenter", "getStar" -> star;
        case "getTerrainCopy", "getPlanets", "getJumpPoints", "getEntities", "getEntitiesWithTag" -> List.of();
        case "updateAllOrbits", "getSecondary", "getTertiary" -> null;
        case "getTags" -> Set.of(tags.get(system % 4));
        case "addCustomEntity" -> {
          if (!"uaf_crate_base".equals(a[2])) throw new AssertionError();
          placed.add(system);
          yield item;
        }
        default -> throw new AssertionError(m);
      }));
    }
    var sector = Global.getSector();
    var random = Misc.random;
    Global.setFactory(WorldCheck.stub(FactoryAPI.class, (p, m, a) -> {
      if (!m.getName().equals("createCircularOrbitWithSpin")) throw new AssertionError(m);
      var orbit = WorldCheck.stub(OrbitAPI.class, (q, method, args) -> switch (method.getName()) {
        case "getFocus" -> a[0];
        case "computeCurrentLocation" -> new Vector2f((float) a[2], 0);
        default -> throw new AssertionError(method);
      });
      geometry.put(orbit, List.of(a[1], a[2], a[3], a[4]));
      return orbit;
    }));
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> systems));
    try {
      for (long seed : List.of(0L, 123456L, 123457L)) {
        placed.clear();
        positions.clear();
        Misc.random = new Random(79L);
        boolean active = seed != 0;
        if (active) CampaignRandom.start(seed);
        try {
          generate.invoke(null);
        } finally {
          if (active) CampaignRandom.finish(null);
        }
        long phase = SimulationRandomStream.mix(seed);
        var order = new ArrayList<>(pool);
        Collections.shuffle(order, SimulationRandomStream.named(phase, SITE + "/shuffle"));
        if (placed.size() != 25 || new HashSet<>(placed).size() != 25 || !pool.containsAll(placed)
            || active && !placed.equals(order.subList(0, 25)))
          throw new AssertionError(placed);
        var fallback = new Random(79L);
        var expected = active ? SimulationRandomStream.named(phase, SITE + "/direct") : fallback;
        var reference = new ArrayList<List<Object>>();
        for (int id : placed) reference.add(geometry
            .get(BaseThemeGenerator.pickUncommonLocation(expected, systems.get(id), 100f, new HashSet<>()).orbit));
        if (reference.contains(null) || !positions.equals(reference) || Misc.random.nextLong() != fallback.nextLong())
          throw new AssertionError(positions);
      }
    } finally {
      Misc.random = random;
      Global.setSector(sector);
      Global.setFactory(factory);
    }
    System.out.println("PASS: UAF crate candidates, first 25 systems and RC10 orbits");
  }
}
