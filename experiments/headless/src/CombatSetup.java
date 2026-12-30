import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.mission.*;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.util.vector.Vector2f;
import probe.RunPhase;

/** Builds a mission on RC10's native objects. Its UI shell supports mods querying state, without traversing it. */
record CombatSetup(CombatEngine engine, List<ShipAPI> deployed) {
  private record Spawn(int side, String variant, String name, float x, float y, float facing) {
  }

  private static List<Spawn> roster(float half) throws IOException {
    float offset = Integer.getInteger("distance", 800) / 2f;
    var ships = new ArrayList<Spawn>();
    ships.add(new Spawn(0, System.getProperty("a", "lasher_Standard"), "A", 0, -offset, 90));
    ships.add(new Spawn(1, System.getProperty("b", "hammerhead_Balanced"), "B", 0, offset, 270));
    var path = Path.of("../deployment.tsv");
    if (Files.exists(path)) for (String line : Files.readAllLines(path)) {
      String[] f = line.split("\t", -1);
      if (f.length != 5) throw new IllegalArgumentException("Expected side, variant, x, y, heading");
      var entry = new Spawn(Integer.parseInt(f[0]), f[1], "Ship " + ships.size(), Float.parseFloat(f[2]),
          Float.parseFloat(f[3]), Float.parseFloat(f[4]));
      if (!(entry.side >= 0 && entry.side <= 1 && Math.abs(entry.x) < half && Math.abs(entry.y) < half
          && entry.facing >= 0 && entry.facing < 360))
        throw new IllegalArgumentException("Invalid placement " + line);
      ships.add(entry);
    }
    return ships;
  }

  static CombatSetup prepare() throws Exception {
    var mission = loadMission();
    shell(mission.engine());
    return mission.deploy();
  }

  static Mission loadMission() throws Exception {
    RunPhase.current = "setup";
    observe("start");
    MissionDefinitionAPI m =
        (MissionDefinitionAPI) Class.forName("com.fs.starfarer.title.C.for").getConstructor().newInstance();
    m.initFleet(FleetSide.PLAYER, "One", FleetGoal.ATTACK, true);
    m.initFleet(FleetSide.ENEMY, "Two", FleetGoal.ATTACK, true);
    float half = Integer.getInteger("mapSize", 8000) / 2f;
    List<Spawn> roster = roster(half);
    var members = new ArrayList<FleetMemberAPI>();
    for (var entry : roster) {
      FleetSide side = entry.side() == 0 ? FleetSide.PLAYER : FleetSide.ENEMY;
      members.add(m.addToFleet(side, entry.variant(), FleetMemberType.SHIP, entry.name(), false));
    }
    m.initMap(-half, half, -half, half);
    observe("roster");
    m.getClass().getMethod("load").invoke(m);
    return new Mission(CombatEngine.getInstance(), roster, members);
  }

  // Both the headless shell and the native reference deploy once the war room exists.
  record Mission(CombatEngine engine, List<Spawn> roster, List<FleetMemberAPI> members) {
    CombatSetup deploy() {
      var ce = engine;
      var deployed = new ArrayList<ShipAPI>();
      for (int i = 0; i < roster.size(); i++) {
        var entry = roster.get(i);
        deployed.add(ce.getFleetManager(entry.side()).spawnFleetMember(members.get(i),
            new Vector2f(entry.x(), entry.y()), entry.facing(), 0f));
      }
      deployed(ce);
      for (int i = 0; i < roster.size(); i++) {
        var ship = deployed.get(i);
        if (ship == null || ship.getOwner() != roster.get(i).side() || ship.getShipAI() == null)
          throw new IllegalStateException("Initial scene, deployment " + i);
      }
      return new CombatSetup(ce, List.copyOf(deployed));
    }
  }

  static CombatState shell(CombatEngine ce) throws Exception {
    BattleStatics.enter(ce);
    System.out.printf("[Probe] map %s x %s%n", ce.getMapWidth(), ce.getMapHeight());
    CombatState ui = new CombatState();
    ui.init(AppDriver.getInstance().getSession());
    // EveryFrameCombatPlugin.init can inspect Global.getCurrentState() inside ce.init().
    CampaignSetup.activate(ui, com.fs.starfarer.api.GameState.COMBAT);
    invokeUI(ui, "resetMemberVariables");
    ce.setCombatUI(ui);
    ce.init();
    observe("engine");
    invokeUI(ui, "resetSomeUIThings");
    ce.setPaused(false);
    ce.preCombat();
    var war = CombatState.class.getDeclaredField("warroom");
    war.setAccessible(true);
    var panel = CombatState.class.getDeclaredField("widgetPanel");
    panel.setAccessible(true);
    war.set(ui, war.getType().getConstructor(CombatState.class, panel.getType()).newInstance(ui, panel.get(ui)));
    ce.getViewport().set(-512, -384, 1024, 768);
    ce.getViewport().setScale(1f);
    System.out.println("Start state " + Global.getCurrentState());
    observe("shell");
    return ui;
  }

  static void deployed(CombatEngine ce) {
    ce.executeRemoves();
    ce.executeAdds();
    observe("deployed");
    for (var fm : ce.getFleetManagers()) if (fm.getAdmiralAI() != null) fm.getAdmiralAI().preCombat();
    ce.executeRemoves();
    ce.executeAdds();
    ce.computeFleetStrengths();
    SimulationRandom.deployed();
  }

  private static void observe(String phase) {
    if (SimulationRandom.TRACE_LIMIT == 0) return;
    System.out.printf("[Setup] %s engine=%s global=%s sessionEntries=%d rng=%016x%n", phase, CombatEngine.hasInstance(),
        Global.getCombatEngine() != null, AppDriver.getInstance().getSession().size(), SimulationRandom.fingerprint());
  }

  static void releaseFocus() {
    // The shell does not traverse. Mirror the terminal UI focus notification from
    // CombatState.traverse before abandoning the per-mission UI and its engine.
    com.fs.starfarer.ui.W.Ô00000();
    if (com.fs.starfarer.ui.W.Ó00000() != null) throw new IllegalStateException("Mission focus was retained");
  }

  static void invokeUI(CombatState ui, String name) throws Exception {
    var call = ui.getClass().getDeclaredMethod(name);
    call.setAccessible(true);
    call.invoke(ui);
  }
}
