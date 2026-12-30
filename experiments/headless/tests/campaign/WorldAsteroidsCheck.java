import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.terrain.AsteroidFieldTerrainPlugin;
import com.fs.starfarer.api.impl.campaign.terrain.AsteroidFieldTerrainPlugin.AsteroidFieldParams;
import java.util.*;

/** Match the installed MagicLib plugin's second count draw, then compare actual orbits. */
public final class WorldAsteroidsCheck {
  private static final String MAGIC = "org.magiclib.terrain.MagicAsteroidFieldTerrainPlugin";
  private static final String SITE = MAGIC.replace('.', '/')
      + ".init(Ljava/lang/String;Lcom/fs/starfarer/api/campaign/SectorEntityToken;Ljava/lang/Object;)V/new";

  static void check() throws Exception {
    var type = new WorldCheck().route(MAGIC);
    var orbits = new ArrayList<Float>();
    var rock = WorldCheck.stub(AsteroidAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCustomData" -> new HashMap<>();
      case "setFacing" -> {
        orbits.add((float) a[0]);
        yield null;
      }
      case "setCircularOrbit" -> {
        for (int i = 1; i < 4; i++) orbits.add((float) a[i]);
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var location = WorldCheck.stub(StarSystemAPI.class, (p, m, a) -> {
      if (!m.getName().equals("addAsteroid")) throw new AssertionError(m);
      orbits.add((float) a[0]);
      return rock;
    });
    var entity = WorldCheck.stub(SectorEntityToken.class, (p, m, a) -> switch (m.getName()) {
      case "getContainingLocation" -> location;
      case "getId" -> "field-test";
      default -> throw new AssertionError(m);
    });
    var sector = Global.getSector();
    var clock = WorldCheck.stub(CampaignClockAPI.class, (p, m, a) -> 927312L);
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> clock));
    try {
      for (long seed : List.of(123456L, 123457L)) {
        var ref = SimulationRandomStream.named(SimulationRandomStream.mix(seed), SITE);
        CampaignRandom.start(seed);
        try {
          for (int i = 0; i < 128; i++) {
            var plugin = (AsteroidFieldTerrainPlugin) type.getConstructor().newInstance();
            int max = i % 4 == 0 ? 11 : 53;
            var params = new AsteroidFieldParams(300, 450, 11, max, 7, 18, "Test");
            plugin.init("asteroid_field", entity, params);
            int count = 11 + (max > 11 ? new Random(ref.nextLong()).nextInt(max - 11) : 0);
            if (params.numAsteroids != count) throw new AssertionError("Field count");
            if (i > 3) continue;
            orbits.clear();
            plugin.regenerateAsteroids();
            var actual = List.copyOf(orbits);
            var original = new org.magiclib.terrain.MagicAsteroidFieldTerrainPlugin();
            original.init("asteroid_field", entity, new AsteroidFieldParams(300, 450, count, count, 7, 18, "Test"));
            orbits.clear();
            original.regenerateAsteroids();
            if (actual.size() != count * 5 || !orbits.equals(actual)) throw new AssertionError("Orbit geometry");
          }
        } finally {
          CampaignRandom.finish(null);
        }
      }
    } finally {
      Global.setSector(sector);
    }
    System.out.println("PASS: MagicLib field counts and clock/id-seeded asteroid geometry");
  }
}
