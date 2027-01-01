package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.fleet.FleetGoal;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.CombatFleetManager.DeploymentSpec;
import java.util.List;

/** Installed mission, from pre-combat through player deployment and subsequent reinforcements. */
public final class FleetMission {
  private final CombatEngine engine;
  private final CombatRegistry registry;
  private final BattleEvents events;
  private final List<FleetMember> fleet;
  private boolean pending, started;

  FleetMission(CombatEngine engine, CombatRegistry registry, BattleEvents events) {
    this.engine = engine;
    this.registry = registry;
    this.events = events;
    var own = engine.getPlayerFleetManager();
    fleet = List.copyOf(own.getFleet().Ó00000());
    var enemy = engine.getEnemyFleetManager(own.getOwner());
    // CombatState's opening decisions precede the first display frame. All positions, ship
    // creation and opposing choices belong to RC10's managers and mission plugins.
    if (engine.getCombatUI().getTutorialOverlay() != null && !engine.isShowDeploymentDialog()) {
      engine.getCombatUI().setPlayerShip(engine.getPlayerShip());
      return;
    }
    own.deployStationAndRelatedIfNeeded();
    enemy.deployStationAndRelatedIfNeeded();
    boolean escaping = own.getGoal() == FleetGoal.ESCAPE;
    boolean pursuing = enemy.getGoal() == FleetGoal.ESCAPE;
    if (engine.isPreDeploy()) {
      float range = engine.getStandoffRange();
      float offset = (engine.getMapHeight() - range) * .5f;
      own.deployAll(pursuing ? offset - range * .5f : offset);
      enemy.deployAll(escaping ? offset - range * .5f : offset);
    } else {
      if (escaping || pursuing)
        (escaping ? own : enemy).deployAll(engine.getInitialEscapeRange() + engine.getContext().getPursuitRangeModifier());
      if (engine.getStandoffRange() <= 0) engine.getContext().setStandoffRange(engine.getMapHeight() - 4500f);
      if (escaping || pursuing) {
        own.setFirstDeployment(false);
        enemy.setFirstDeployment(false);
        pending = pursuing;
      } else {
        pending = !automatic(own);
        automatic(enemy);
      }
    }
    CombatMission.completeDeployment(engine);
    engine.getCombatUI().setPlayerShip(engine.getPlayerShip());
  }

  private boolean automatic(CombatFleetManager manager) {
    manager.setFirstDeployment(true);
    if (manager.getReserves().size() != 1 || manager.isDeployedStation()
        || engine.getContext().getInitialNumSteps() > 0) return false;
    manager.deployAll((engine.getMapHeight() - engine.getStandoffRange()) * .5f);
    manager.setFirstDeployment(false);
    return true;
  }

  public boolean awaitingDeployment() { return pending; }
  public List<FleetMember> fleet() { return fleet; }

  /** Close after native deployment or cancellation. On cancellation the command shuttle stays in control. */
  public void closeDeployment() {
    registry.requireActive();
    if (!pending) throw new IllegalStateException("No pending deployment");
    pending = false;
  }

  /** A deployment references the accepted roster, never the transient order of a UI grid or a set. */
  public record Entry(int slot, String location) {}

  public void deploy(List<Entry> entries) throws ReflectiveOperationException {
    registry.requireActive();
    var manager = engine.getPlayerFleetManager();
    var spec = new DeploymentSpec();
    int points = manager.getAvailableFleetPoints();
    for (var entry : entries) {
      var member = fleet.get(entry.slot());
      if (!manager.getReserves().contains(member) || !member.canBeDeployedForCombat() || member.isAlly()
          || spec.o00000(member) || member.getDeploymentPointsCost() > points)
        throw new IllegalArgumentException("Invalid deployment of " + member.getShipName());
      points -= (int) member.getDeploymentPointsCost();
      spec.Ò00000(member);
      if (entry.location().isEmpty()) continue;
      var order = spec.Object(member);
      // The public deployment location enum's package collides with the fleet class in Java.
      var location = order.getClass().getMethod("o00000").getReturnType();
      var side = location.getMethod("valueOf", String.class).invoke(null, entry.location());
      order.getClass().getMethod("o00000", location).invoke(order, side);
    }
    if (spec.Õ00000()) throw new IllegalArgumentException("Empty deployment");
    spec.o00000();
    manager.deploy(spec);
    engine.executeAdds();
    pending = false;
  }

  public CombatSession start(boolean textureBindings) throws ReflectiveOperationException {
    registry.requireActive();
    if (started || pending) throw new IllegalStateException("Mission already started or awaiting deployment");
    started = true;
    if (CombatRandom.active()) CombatRandom.deployed();
    HeadlessAgent.checkDeployment();
    return new CombatSession(engine, registry, textureBindings, events);
  }
}
