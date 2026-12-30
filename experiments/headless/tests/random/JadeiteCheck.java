import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import data.hullmods.Jadeite_self_charge;
import data.weapons.Jadeite_slip_beam;
import data.weapons.Jadeite_stone;
import java.util.Map;
import java.util.Random;
import org.lwjgl.util.vector.Vector2f;

/** Reproduce the Talc Lance roll and Gravel Cannon spread on the actual mod scripts. */
final class JadeiteCheck {
  static void run() throws Exception {
    for (String hull : new String[]{"Jadeite_amor", "Jadeite_fire", "JadeiteDefensivePlating$JadeitePlatingScript"})
      RandomChecks.require(RandomChecks.inspect("data/hullmods/" + hull, "nextSeed") == 1);
    RandomChecks.require(RandomChecks.inspect("data/shipsystems/scripts/FDS_QuantumGeneratorScript", "draw") == 6);
    selfCharge();
    int[] effects = new int[2];
    var target = RandomChecks.stub(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getParentStation" -> null;
      case "getFacing" -> 90f;
      case "getHullSize" -> ShipAPI.HullSize.CAPITAL_SHIP;
      case "getAngularVelocity" -> 0f;
      case "getMaxTurnRate" -> 12f;
      case "setJitter" -> {
        effects[0]++;
        yield null;
      }
      case "setAngularVelocity" -> {
        RandomChecks.require((float) a[0] == 1.05f);
        effects[1]++;
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var source = RandomChecks.stub(ShipAPI.class, (p, m, a) -> 270f);
    var damage = RandomChecks.stub(DamageAPI.class, (p, m, a) -> 150f);
    var beam = RandomChecks.stub(BeamAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getDamageTarget" -> target;
      case "getSource" -> source;
      case "getDamage" -> damage;
      case "getBrightness" -> 1f;
      default -> throw new AssertionError(m);
    });
    var velocity = new Vector2f();
    var shot = RandomChecks.stub(DamagingProjectileAPI.class, (p, m, a) -> velocity);
    var gun = RandomChecks.stub(WeaponAPI.class, (p, m, a) -> 2f);
    var lance = new Jadeite_slip_beam();
    var stone = new Jadeite_stone();
    var turns = SimulationRandomStream.named(42, "JADEITE_SLIP.seed");
    var spread = SimulationRandomStream.named(42, "JADEITE_STONE");
    SimulationRandom.start(42);
    int expected = 0;
    for (int i = 0; i < 64; i++) {
      if (new Random(turns.nextLong()).nextInt(100) >= 80) expected++;
      lance.advance(1f / 60f, null, beam);
      RandomChecks.require(effects[0] == expected && effects[1] == expected);
      velocity.set(100f, -300f);
      stone.onFire(shot, gun, null);
      RandomChecks.require(velocity.x == 100f + (0.5f - (float) spread.nextDouble()) * 28f);
      RandomChecks.require(velocity.y == -300f + (0.5f - (float) spread.nextDouble()) * 28f);
    }
    RandomChecks.require(expected > 0 && expected < 64);
    SimulationRandom.report();
  }

  // At full flux the first eligible tick always discharges. Preserve the threshold,
  // both bounded rolls, the self-target and the capital ship's 30 point flux reduction.
  private static void selfCharge() {
    var rolls = SimulationRandomStream.named(42, "JADEITE_CHARGE.seed");
    rolls.nextLong(); // First seed selects whether to discharge.
    float expected = 300f * (0.6f + new Random(rolls.nextLong()).nextInt(10) / 10f);
    float[] observed = new float[2];
    var flux = RandomChecks.stub(FluxTrackerAPI.class, (p, m, a) -> switch (m.getName()) {
      case "isVenting" -> false;
      case "getHardFlux" -> 0f;
      case "setCurrFlux" -> {
        observed[1] = (float) a[0];
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var ship = RandomChecks.stub(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getCustomData" -> Map.of("Jadeite_currenthpplating", 10f, "Jadeite_maxhpplating", 50f);
      case "getMaxFlux", "getCurrFlux" -> 25000f;
      case "getFluxTracker" -> flux;
      case "getLocation" -> new Vector2f();
      case "getHullSize" -> ShipAPI.HullSize.CAPITAL_SHIP;
      case "getPhaseCloak", "setCustomData" -> null;
      default -> throw new AssertionError(m);
    });
    var previous = Global.getCombatEngine();
    Global.setCombatEngine(RandomChecks.stub(CombatEngineAPI.class, (p, m, a) -> {
      RandomChecks.require(m.getName().equals("spawnEmpArcPierceShields"));
      RandomChecks.require(a[0] == ship && a[2] == ship && a[3] == ship);
      observed[0] = (float) a[5];
      return null;
    }));
    try {
      var core = new Jadeite_self_charge();
      SimulationRandom.start(42);
      long initial = SimulationRandom.fingerprint();
      core.advanceInCombat(ship, 0.4f);
      RandomChecks.require(initial == SimulationRandom.fingerprint() && observed[0] == 0f);
      core.advanceInCombat(ship, 0.06f);
      RandomChecks.require(observed[0] == expected && observed[1] == 24970f);
      SimulationRandom.report();
    } finally {
      Global.setCombatEngine(previous);
    }
  }
}
