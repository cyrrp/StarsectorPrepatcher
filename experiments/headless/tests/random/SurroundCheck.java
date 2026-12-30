import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.combat.*;
import data.scripts.Farsight_Drive_ModPlugin;
import java.util.ArrayList;
import java.util.List;

/** Drive the mod's real missile AI picker and its seeded direction, phase and speed choices. */
final class SurroundCheck {
  private static ShipAPI ship(String id, int hash) {
    var variant = RandomChecks.stub(ShipVariantAPI.class, (p, m, a) -> List.of());
    return RandomChecks.stub(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getVariant" -> variant;
      case "hashCode" -> hash;
      case "getId" -> id;
      default -> throw new AssertionError(m);
    });
  }

  private static List<Object> volley(int hash, String owner, String target) throws Exception {
    var plugin = new Farsight_Drive_ModPlugin();
    var source = ship(owner, hash);
    var destination = ship(target, hash + 1);
    var values = new ArrayList<>();
    SimulationRandom.start(42);
    for (int i = 0; i < 4; i++) {
      int identity = hash + i;
      var missile = RandomChecks.stub(MissileAPI.class, (p, m, a) -> switch (m.getName()) {
        case "getProjectileSpecId" -> "FSD_Proliferation_warhead";
        case "getSource" -> source;
        case "getMaxSpeed" -> 300f;
        case "hashCode" -> identity;
        default -> throw new AssertionError(m);
      });
      var ai = (GuidedMissileAI) plugin.pickMissileAI(missile, source).plugin;
      ai.setTarget(destination);
      for (String name : List.of("missileId", "direction", "phaseOffset", "speedMultiplier")) {
        var field = ai.getClass().getDeclaredField(name);
        field.setAccessible(true);
        var value = field.get(ai);
        if (name.equals("missileId")) RandomChecks.require(!values.contains(value));
        values.add(value);
      }
    }
    // Exactly the four pre-existing Math.random() constructor draws.
    var stream = SimulationRandom.stream(SimulationRandom.Domain.MOD.ordinal());
    RandomChecks.require(((SimulationRandomStream) stream).calls() == 8);
    if (SimulationRandom.TRACE_STREAMS) SimulationRandom.dump(0);
    SimulationRandom.report();
    return values;
  }

  static void run() throws Exception {
    var result = volley(21, "carrier", "a");
    RandomChecks.require(!result.equals(volley(21, "carrier", "b")));
    RandomChecks.require(!result.equals(volley(21, "second", "a")));
    RandomChecks.require(result.equals(volley(208, "carrier", "a")));
    var ship = ship("fallback", 77);
    RandomChecks.require(SimulationRandom.surroundMissile(ship, ship) == 77);
    RandomChecks.require(SimulationRandom.surroundTarget(ship) == 77);
  }
}
