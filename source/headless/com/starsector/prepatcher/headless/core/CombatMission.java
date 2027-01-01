package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.mission.*;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.lwjgl.util.vector.Vector2f;

/** RC10 mission construction. Both the headless driver and the rendering reference use the same deployment. */
public final class CombatMission {
  public record Placement(int side, String variant, String name, float x, float y, float facing) {
    public Placement {
      Objects.requireNonNull(variant);
      Objects.requireNonNull(name);
      if (side < 0 || side > 1 || !Float.isFinite(x) || !Float.isFinite(y) || !(facing >= 0 && facing < 360))
        throw new IllegalArgumentException("Invalid placement for " + variant);
    }
  }

  private final CombatEngine engine;
  private final List<Placement> roster;
  private final List<FleetMemberAPI> members;
  private boolean deployed;

  private CombatMission(CombatEngine engine, List<Placement> roster, List<FleetMemberAPI> members) {
    this.engine = engine;
    this.roster = roster;
    this.members = members;
  }

  public CombatEngine engine() {
    return engine;
  }

  /** Construct the map and fleets before either driver initializes combat plugins. */
  public static CombatMission load(int size, List<Placement> placements) throws ReflectiveOperationException {
    return load(size, placements, null);
  }

  static CombatMission load(int size, List<Placement> placements, ByteBuffer refit) throws ReflectiveOperationException {
    if (size <= 0) throw new IllegalArgumentException("Invalid map size");
    float half = size / 2f;
    var roster = List.copyOf(placements);
    for (var entry : roster) {
      if (Math.abs(entry.x()) >= half || Math.abs(entry.y()) >= half)
        throw new IllegalArgumentException("Outside map: " + entry);
    }
    if (refit != null && (roster.isEmpty() || roster.getFirst().side() != 0))
      throw new IllegalArgumentException("Expected a player ship first");
    MissionDefinitionAPI m =
        (MissionDefinitionAPI) Class.forName("com.fs.starfarer.title.C.for").getConstructor().newInstance();
    m.initFleet(FleetSide.PLAYER, "One", FleetGoal.ATTACK, true);
    m.initFleet(FleetSide.ENEMY, "Two", FleetGoal.ATTACK, true);
    var members = new ArrayList<FleetMemberAPI>();
    for (var entry : roster) {
      FleetSide side = entry.side() == 0 ? FleetSide.PLAYER : FleetSide.ENEMY;
      members.add(m.addToFleet(side, entry.variant(), FleetMemberType.SHIP, entry.name(), false));
    }
    if (refit != null) MissionRefit.apply(members.getFirst(), roster.getFirst().variant(), refit);
    m.initMap(-half, half, -half, half);

    m.getClass().getMethod("load").invoke(m);
    return new CombatMission(CombatEngine.getInstance(), roster, members);
  }

  /** Spawn once the war room exists. Return the original ships in placement order, excluding attached modules. */
  public List<ShipAPI> deploy() {
    if (deployed || !CombatEngine.hasInstance() || CombatEngine.getInstance() != engine)
      throw new IllegalStateException("Mission already deployed or closed");
    deployed = true;
    var ships = new ArrayList<ShipAPI>(roster.size());
    for (int i = 0; i < roster.size(); i++) {
      var entry = roster.get(i);
      ships.add(engine.getFleetManager(entry.side()).spawnFleetMember(members.get(i),
          new Vector2f(entry.x(), entry.y()), entry.facing(), 0f));
    }
    completeDeployment(engine);
    for (int i = 0; i < ships.size(); i++) {
      var ship = ships.get(i);
      if (ship == null || ship.getOwner() != roster.get(i).side() || ship.getShipAI() == null)
        throw new IllegalStateException("Initial scene, deployment " + i);
    }
    if (CombatRandom.active()) CombatRandom.deployed();
    return List.copyOf(ships);
  }

  /** Initialize RC10 state queried by plugins. Neither missions nor campaign encounters traverse the UI. */
  public static CombatState initialize(CombatEngine ce) throws ReflectiveOperationException {
    CombatState ui = new CombatState();
    ui.init(AppDriver.getInstance().getSession());
    // EveryFrameCombatPlugin.init can inspect Global.getCurrentState() inside ce.init().
    GameResources.activate(ui, GameState.COMBAT);
    invokeUI(ui, "resetMemberVariables");
    ce.setCombatUI(ui);
    ce.init();
    invokeUI(ui, "resetSomeUIThings");
    ce.setPaused(false);
    ce.preCombat();
    var war = CombatState.class.getDeclaredField("warroom");
    war.setAccessible(true);
    var panel = CombatState.class.getDeclaredField("widgetPanel");
    panel.setAccessible(true);
    war.set(ui, war.getType().getConstructor(CombatState.class, panel.getType()).newInstance(ui, panel.get(ui)));
    var settings = Global.getSettings();
    float width = settings.getScreenWidth(), height = settings.getScreenHeight();
    ce.getViewport().set(-width / 2, -height / 2, width, height);
    ce.getViewport().setScale(1f);
    return ui;
  }

  /** Finalize fleet AI after a custom deployment such as a campaign encounter. */
  public static void completeDeployment(CombatEngine ce) {
    ce.executeRemoves();
    ce.executeAdds();
    for (var fm : ce.getFleetManagers()) if (fm.getAdmiralAI() != null) fm.getAdmiralAI().preCombat();
    ce.executeRemoves();
    ce.executeAdds();
    ce.computeFleetStrengths();
  }

  public static void releaseFocus() {
    // The shell does not traverse. Mirror the terminal UI focus notification from
    // CombatState.traverse before abandoning the per-mission UI and its engine.
    com.fs.starfarer.ui.W.Ô00000();
    if (com.fs.starfarer.ui.W.Ó00000() != null) throw new IllegalStateException("Mission focus was retained");
  }

  private static void invokeUI(CombatState ui, String name) throws ReflectiveOperationException {
    var call = ui.getClass().getDeclaredMethod(name);
    call.setAccessible(true);
    call.invoke(ui);
  }
}
