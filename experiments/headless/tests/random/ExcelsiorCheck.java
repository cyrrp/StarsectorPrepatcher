import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import data.scripts.hullmods.SWP_ExcelsiorReactor;
import org.lazywizard.lazylib.MathUtils;
import org.lwjgl.util.vector.Vector2f;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Random;

/** Drive the real venting effect through LazyLib's visible-enemy query and SWP's EMP range gate. */
final class ExcelsiorCheck {
  private static ShipAPI ship(String id, int side) {
    var shield = RandomChecks.stub(ShieldAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isOn", "isWithinArc" -> true;
      case "getRadius" -> 5f;
      default -> throw new AssertionError(m);
    });
    var flux = RandomChecks.stub(FluxTrackerAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isOverloaded" -> false;
      case "isVenting" -> true;
      case "getCurrFlux" -> 4000f;
      default -> throw new AssertionError(m);
    });
    var stats = RandomChecks.stub(MutableShipStatsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getVentRateMult" -> new MutableStat(1f);
      case "getFluxDissipation" -> new MutableStat(3000f);
      default -> throw new AssertionError(m);
    });
    return RandomChecks.stub(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "hashCode" -> id.hashCode();
      case "equals" -> p == a[0];
      case "getId" -> id;
      case "getOwner" -> side;
      case "isHulk", "isShuttlePod" -> false;
      case "getLocation" -> new Vector2f(side * 40, 0);
      case "getCollisionRadius" -> 10f;
      case "getShield" -> shield;
      case "getFluxTracker" -> flux;
      case "getMutableStats" -> stats;
      case "getAllWeapons" -> List.of();
      default -> throw new AssertionError(m);
    });
  }

  private static String vent(long prior, List<ShipAPI> enemies) {
    var source = ship("source", 0);
    var targets = new StringBuilder();
    var custom = new HashMap<String, Object>();
    var visible = RandomChecks.stub(FogOfWarAPI.class, (p, m, a) -> true);
    Global.setCombatEngine(RandomChecks.stub(CombatEngineAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCustomData" -> custom;
      case "getFogOfWar" -> visible;
      case "getShips" -> enemies;
      case "isPaused" -> false;
      case "spawnEmpArc" -> {
        RandomChecks.require(a[0] == source && a[4] == DamageType.ENERGY);
        RandomChecks.require((float) a[5] == 2800f && (float) a[6] == 2800f);
        targets.append(((ShipAPI) a[3]).getId());
        yield null;
      }
      default -> throw new AssertionError(m);
    }));
    var shared = MathUtils.getRandom();
    shared.setSeed(prior);
    SimulationRandom.start(42);
    var reactor = new SWP_ExcelsiorReactor();
    for (int i = 0; i < 8; i++) reactor.advanceInCombat(source, .1f);
    SimulationRandom.report();
    RandomChecks.require(shared == MathUtils.getRandom() && shared.nextLong() == new Random(prior).nextLong());
    return targets.toString();
  }

  static void run() {
    var previous = Global.getCombatEngine();
    try {
      var enemies = new ArrayList<>(List.of(ship("A", 1), ship("B", 1), ship("C", 1)));
      RandomChecks.require(vent(150, enemies).equals("CBBBBBCC"));
      RandomChecks.require(vent(580, enemies).equals("CBBBBBCC"));
      enemies.add(enemies.removeFirst());
      RandomChecks.require(vent(580, enemies).equals("ACCCCCAA"));
      var original = new Random(737);
      RandomChecks.require(SimulationRandom.excelsiorTarget(original, 3) == new Random(737).nextInt(3));
    } finally {
      Global.setCombatEngine(previous);
    }
  }
}
