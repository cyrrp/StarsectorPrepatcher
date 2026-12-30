import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.starsector.prepatcher.headless.compat.BattleStatics;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.core.CombatMission;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import probe.RunPhase;

/** Command-line placements, mod hooks and tracing shared with the rendering reference. */
record CombatSetup(CombatEngine engine, List<ShipAPI> deployed) {
  private static List<Placement> roster() throws IOException {
    float offset = Integer.getInteger("distance", 800) / 2f;
    var ships = new ArrayList<Placement>();
    ships.add(new Placement(0, System.getProperty("a", "lasher_Standard"), "A", 0, -offset, 90));
    ships.add(new Placement(1, System.getProperty("b", "hammerhead_Balanced"), "B", 0, offset, 270));
    var path = Path.of("../deployment.tsv");
    if (Files.exists(path)) for (String line : Files.readAllLines(path)) {
      String[] f = line.split("\t", -1);
      if (f.length != 5) throw new IllegalArgumentException("Expected side, variant, x, y, heading");
      var entry = new Placement(Integer.parseInt(f[0]), f[1], "Ship " + ships.size(), Float.parseFloat(f[2]),
          Float.parseFloat(f[3]), Float.parseFloat(f[4]));
      ships.add(entry);
    }
    return ships;
  }

  static CombatSetup prepare(StandaloneBattle battle) throws Exception {
    RunPhase.current = "setup";
    observe("start");
    var mission = battle.prepare(Integer.getInteger("mapSize", 8000), roster());
    observe("shell");
    return deploy(mission);
  }

  static CombatMission loadMission() throws Exception {
    RunPhase.current = "setup";
    observe("start");
    return CombatMission.load(Integer.getInteger("mapSize", 8000), roster());
  }

  static CombatSetup deploy(CombatMission mission) {
    var ships = mission.deploy();
    observe("ready");
    return new CombatSetup(mission.engine(), ships);
  }

  static CombatState shell(CombatEngine ce) throws ReflectiveOperationException {
    BattleStatics.enter(ce);
    System.out.printf("[Probe] map %s x %s%n", ce.getMapWidth(), ce.getMapHeight());
    var ui = CombatMission.initialize(ce);
    System.out.println("Start state " + Global.getCurrentState());
    observe("shell");
    return ui;
  }

  private static void observe(String phase) {
    if (SimulationRandom.TRACE_LIMIT == 0) return;
    System.out.printf("[Setup] %s engine=%s global=%s sessionEntries=%d rng=%016x%n", phase, CombatEngine.hasInstance(),
        Global.getCombatEngine() != null, AppDriver.getInstance().getSession().size(), SimulationRandom.fingerprint());
  }
}
