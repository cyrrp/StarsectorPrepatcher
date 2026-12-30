package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import java.util.List;

/** Direct campaign engagement against a single ship. No stations, partial fleets or reinforcements. */
final class EncounterDeployment {
  private EncounterDeployment() {}

  static void begin(CombatEngine ce, List<FleetMemberAPI> player, List<FleetMemberAPI> enemy) {
    if (ce.isSimulation() || ce.getPlayerId() != 0 || enemy.size() != 1 || !ce.getShips().isEmpty()
        || !ce.getObjectives().isEmpty())
      throw new IllegalStateException("Expected an empty engagement against a single ship");
    var own = ce.getFleetManager(0);
    var other = ce.getFleetManager(1);
    ready(own, player);
    ready(other, enemy);
    own.deployStationAndRelatedIfNeeded();
    other.deployStationAndRelatedIfNeeded();
    // CombatState.prepare auto-deploys singletons before AdmiralAI.preCombat. A larger
    // player fleet stays in reserve while computeFleetStrengths caches its flagship cost.
    own.setFirstDeployment(true);
    if (player.size() == 1) deploy(ce, own);
    other.setFirstDeployment(true);
    deploy(ce, other);
  }

  private static void deploy(CombatEngine ce, CombatFleetManager manager) {
    manager.deployAll((ce.getMapHeight() - ce.getStandoffRange()) * 0.5f);
    manager.setFirstDeployment(false);
  }

  static void finish(CombatEngine ce, List<FleetMemberAPI> player, List<FleetMemberAPI> enemy,
      CampaignBattle battle) {
    var own = ce.getFleetManager(0);
    if (player.size() > 1) {
      // Recheck the live reserves after preCombat. deployAll itself ignores the UI's DP limit.
      int cost = checkSelection(own, player);
      battle.selection(player.size(), cost, own.getAvailableFleetPoints());
      deploy(ce, own);
      ce.executeRemoves();
      ce.executeAdds();
    }
    verify(own, player, ce.getShips(), 0);
    verify(ce.getFleetManager(1), enemy, ce.getShips(), 1);
  }

  static void ready(CombatFleetManagerAPI manager, List<FleetMemberAPI> source) {
    var reserves = manager.getReservesCopy();
    if (source.isEmpty() || manager.isDeployedStation() || !manager.getDeployedCopyDFM().isEmpty()
        || reserves.size() != source.size())
      throw new IllegalStateException("Expected intact fleets in reserve");
    for (var member : source) {
      if (source.stream().filter(m -> m == member).count() != 1 || reserves.stream().noneMatch(m -> m == member)
          || member.isAlly() || member.isStation() || member.isFighterWing() || !member.canBeDeployedForCombat())
        throw new IllegalStateException("Expected distinct, ready ships without stations");
    }
  }

  static int checkSelection(CombatFleetManagerAPI manager, List<FleetMemberAPI> source) {
    ready(manager, source);
    int available = manager.getMaxStrength() - manager.getCurrStrength();
    int cost = 0;
    // RC10 FleetMember.getDeploymentPointsCost returns rounded DP for ships.
    for (var member : source) {
      float points = member.getDeploymentPointsCost();
      if (!Float.isFinite(points) || points < 0 || points != Math.rint(points) || (double) points + cost > available)
        throw new IllegalStateException("Cannot deploy full fleet: " + cost + "+" + points + " of " + available);
      cost += (int) points;
    }
    return cost;
  }

  static void verify(CombatFleetManagerAPI manager, List<FleetMemberAPI> source, List<ShipAPI> live, int side) {
    if (manager.isDeployedStation() || !manager.getReservesCopy().isEmpty())
      throw new IllegalStateException("Incomplete deployment on side " + side);
    var deployed = manager.getDeployedCopyDFM();
    for (var member : source) {
      // Modules and drones can add live objects. Check each original in both directions.
      var ship = manager.getShipFor(member);
      var entry = ship == null ? null : manager.getDeployedFleetMember(ship);
      if (entry == null || entry.getShip() != ship || entry.getMember() != member
          || deployed.stream().filter(d -> d.getMember() == member).count() != 1
          || live.stream().filter(s -> s == ship).count() != 1 || ship.getOwner() != side || !ship.isAlive()
          || ship.isShuttlePod())
        throw new IllegalStateException("Missing or mismatched deployed ship on side " + side);
    }
  }

  static void verifyFlagship(CombatFleetManagerAPI manager, ShipAPI ship, FleetMemberAPI expected) {
    var deployed = ship == null ? null : manager.getDeployedFleetMember(ship);
    if (deployed == null || ship.isShuttlePod() || ship.controlsLocked() || expected == null
        || deployed.getMember() != expected || deployed.getShip() != ship)
      throw new IllegalStateException("No available player flagship");
  }
}
