import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.CombatEffects;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Change one getter at a time on a stationary ship. Reject unexpected reads and calls. */
final class TraceCheck {
  private static <T> T mock(Class<T> type, Map<String, Object> values) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (o, m, args) -> {
      if (!values.containsKey(m.getName())) throw new AssertionError(m);
      return values.get(m.getName());
    }));
  }

  private record Change(Map<String, Object> values, String field, Object value) {
  }

  public static void main(String[] args) throws Exception {
    var ship = new HashMap<String, Object>();
    var flux = new HashMap<String, Object>();
    var drive = new HashMap<String, Object>();
    for (var field : List.of("isDefenseDisabled", "isShipSystemDisabled", "isRetreating", "isDirectRetreat"))
      ship.put(field, false);
    for (var field : List.of("isFlamingOut", "isDisabled", "isAccelerating", "isAcceleratingBackwards",
        "isDecelerating", "isTurningLeft", "isTurningRight", "isStrafingLeft", "isStrafingRight"))
      drive.put(field, false);
    flux.put("isOverloaded", false);
    flux.put("isVenting", false);
    flux.put("getOverloadTimeRemaining", 0f);
    flux.put("getHardFlux", 0f);
    ship.put("getHullSpec", mock(ShipHullSpecAPI.class, Map.of("getHullId", "test")));
    ship.put("getEngineController", mock(ShipEngineControllerAPI.class, drive));
    ship.put("getFluxTracker", mock(FluxTrackerAPI.class, flux));
    ship.put("getOwner", 0);
    ship.put("getLocation", new Vector2f());
    ship.put("getVelocity", new Vector2f());
    for (var field : List.of("getFacing", "getAngularVelocity", "getHitpoints", "getCurrFlux")) ship.put(field, 0f);
    ship.put("isAlive", true);
    ship.put("isHulk", false);
    ship.put("isPhased", false);
    for (var field : List.of("getShipTarget", "getArmorGrid", "getSystem", "getShield")) ship.put(field, null);
    ship.put("getMouseTarget", new Vector2f());
    ship.put("getShieldTarget", new Vector2f());
    ship.put("getAllWeapons", List.of());
    var ships = List.of(mock(ShipAPI.class, ship));
    var engine = mock(CombatEngineAPI.class, Map.of("getShips", ships, "getTotalElapsedTime", 0f, "getProjectiles",
        List.of(), "getMissiles", List.of(), "getBeams", List.of()));
    var path = Path.of("state.tsv");
    var changes = new ArrayList<Change>();
    for (var values : List.of(ship, drive, flux)) {
      for (var field : values.keySet()) {
        if (Boolean.FALSE.equals(values.get(field))) changes.add(new Change(values, field, true));
      }
    }
    changes.add(new Change(flux, "getOverloadTimeRemaining", Float.MIN_VALUE));
    for (var field : List.of("getMouseTarget", "getShieldTarget")) {
      changes.add(new Change(ship, field, new Vector2f(-0f, 0f)));
      changes.add(new Change(ship, field, new Vector2f(0f, -0f)));
      changes.add(new Change(ship, field, null));
    }
    for (var id : List.of("A", "B"))
      changes.add(new Change(ship, "getShipTarget", mock(ShipAPI.class, Map.of("getId", id))));
    changes.add(new Change(ship, "getEngineController", null));

    SimulationRandom.start(42L);
    try (var ids = new CombatEffects(new CombatSeeds(42L, 1L)); var trace = new StateTrace(path)) {
      ids.register(ships);
      trace.commit(engine, ids, 0);
      for (var change : changes) {
        var original = change.values.put(change.field, change.value);
        trace.commit(engine, ids, 0);
        change.values.put(change.field, original);
      }
      trace.commit(engine, ids, 0);
    } finally {
      SimulationRandom.report();
    }

    var rows = Files.readAllLines(path);
    if (rows.size() != changes.size() + 3 || !rows.get(1).equals(rows.getLast())
        || !rows.getFirst().equals("tick\telapsedBits\trng\tship\tarmor\tweapon\tprojectile\tmissile\tbeam"))
      throw new AssertionError(rows);
    var baseline = rows.get(1).split("\t");
    var hashes = new HashSet<String>();
    hashes.add(baseline[3]);
    for (int i = 0; i < changes.size(); i++) {
      var row = rows.get(i + 2).split("\t");
      if (!hashes.add(row[3])) throw new AssertionError("Undetected or ambiguous " + changes.get(i).field);
      row[3] = baseline[3];
      if (!Arrays.equals(baseline, row)) throw new AssertionError("Other columns changed for " + changes.get(i).field);
    }
    System.out.println("Distinct ship traces for " + changes.size() + " single-field changes");
  }
}
