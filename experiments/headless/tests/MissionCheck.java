import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Installed mission definitions, deployment, mission defeat and an observed/unobserved replay in one JVM. */
public final class MissionCheck {
  private record Result(int steps, int winner, long rng, float hp) {}

  private static void require(boolean value, String message) {
    if (!value) throw new IllegalStateException(message);
  }

  private static Result run(MissionSelection preview, int limit, boolean observe, boolean lose) throws Exception {
    var accepted = MissionSelection.decode(preview.encode());
    require(accepted.equals(preview), "Changed mission in transit");
    try (var scope = StandaloneBattle.open()) {
      var mission = scope.mission(42, accepted);
      var ce = CombatEngine.getInstance();
      require(ce.getMissionId().equals(preview.id()), "Changed mission");
      for (var manager : ce.getFleetManagers()) {
        var roster = manager.getOwner() == 0 ? preview.player() : preview.enemy();
        var fleet = manager.getFleet().Ó00000();
        require(roster.size() == fleet.size(), "Fleet size changed");
        for (int i = 0; i < roster.size(); i++) {
          var expected = roster.get(i);
          var member = fleet.get(i);
          require(expected.variant().equals(member.getSpecId()) && expected.flagship() == member.isFlagship()
              && expected.name().equals(member.getShipName()), "Changed ship " + expected);
        }
      }
      var own = ce.getPlayerFleetManager();
      boolean first = preview.id().equals("afistfulofcredits");
      if (first) require(mission.awaitingDeployment() && own.getReserves().size() == 2
          && ce.getEnemyFleetManager().getDeployed().size() == 1, "Opening differs from the RC10 deployment dialog");
      if (mission.awaitingDeployment()) {
        int points = own.getAvailableFleetPoints();
        var selected = new ArrayList<FleetMission.Entry>();
        for (var member : own.getReserves()) {
          if (member.isAlly() || member.getDeploymentPointsCost() > points) continue;
          selected.add(new FleetMission.Entry(mission.fleet().indexOf(member), ""));
          points -= (int) member.getDeploymentPointsCost();
        }
        if (first) {
          mission.deploy(selected.subList(0, 1));
          require(own.getReserves().size() == 1, "Lost reserve");
          mission.deploy(selected.subList(1, 2));
        } else mission.deploy(selected);
        require(own.getAvailableFleetPoints() == points, "Deployment point mismatch");
      }
      var session = mission.start(false);
      var flagship = ce.getPlayerShip();
      int id = CombatRegistry.registeredId(flagship);
      session.pilot(id);
      if (lose) ce.applyDamage(flagship, flagship.getLocation(), 1_000_000, DamageType.HIGH_EXPLOSIVE,
          0, true, false, null);
      while (session.tick() < limit && !ce.isCombatOver()) {
        var p = flagship.getLocation();
        session.fly(0, session.tick() == 1 ? new byte[]{32, (byte) 160} : new byte[0],
            p.x, p.y + 200, p.x - 1024, p.y - 768, 2f);
        if (observe) {
          session.instruments(id);
          session.view();
        }
      }
      if (lose) require(ce.isCombatOver() && ce.getWinningSideId() == 1
          && own.getDeployed().stream().anyMatch(m -> m.getShip() != null && m.getShip().isAlive()),
          "Defeat-on-loss trigger did not decide the battle with a surviving ally");
      var result = new Result(session.tick(), ce.getWinningSideId(), CombatRandom.fingerprint(), flagship.getHitpoints());
      System.out.println("Mission " + preview.id() + " " + result);
      return result;
    }
  }

  private static void check(String[] args) throws Exception {
    HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
    // Must run in a fresh JVM. No previous battle has loaded weapon listeners.
    var random = MissionSelection.preview(MissionSelection.definition("randombattle1"));
    try (var scope = StandaloneBattle.open()) {
      var mission = scope.mission(42, random);
      var ce = CombatEngine.getInstance();
      require(ce.getFleetManagers().stream().allMatch(m -> m.getDeployed().isEmpty()), "Expected both fleets in reserve");
      mission.cancelDeployment();
      var flight = mission.start(false);
      require(ce.getPlayerShip().isShuttlePod(), "Expected the command shuttle");
      mission.deploy(List.of(new FleetMission.Entry(0, "")));
      flight.followFlagship();
      require(ce.getPlayerFleetManager().getReserves().size() == random.player().size() - 1, "Late deployment");
    }
    var first = MissionSelection.preview(MissionSelection.definition("afistfulofcredits"));
    var result = run(first, 20000, false, false);
    require(result.winner >= 0, "Opening mission did not finish");
    run(first, 900, true, true);
    for (String id : args) {
      var preview = MissionSelection.preview(MissionSelection.definition(id));
      var baseline = run(preview, 240, false, false);
      require(baseline.equals(run(preview, 240, true, false)), "Changed opening for " + id);
    }
    require(result.equals(run(first, 20000, true, false)), "Changed outcome after intervening missions");
    HeadlessAgent.check();
  }

  public static void main(String[] args) {
    try {
      check(args);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
