import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.*;
import com.starsector.prepatcher.headless.core.CombatMission.Placement;
import com.starsector.prepatcher.headless.core.FleetMission.Entry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Drive the installed controls between ticks, then keep the target camera on a surviving wingman. */
public final class PausedPilotCheck {
  private static void require(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }

  private record Motion(int tick, float time, float x, float y, float vx, float vy, float facing) {
    static Motion read(CombatSession session) {
      var engine = CombatEngine.getInstance();
      var ship = engine.getPlayerShip();
      return new Motion(session.tick(), engine.getTotalElapsedTime(true), ship.getLocation().x, ship.getLocation().y,
          ship.getVelocity().x, ship.getVelocity().y, ship.getFacing());
    }
  }

  private record Pilot(CombatSession session, int directId, ShipAPI target) {
    Instruments input(boolean paused, int held, int... keys) throws ReflectiveOperationException {
      var edges = new byte[keys.length];
      for (int i = 0; i < keys.length; i++) edges[i] = (byte) keys[i];
      var p = target.getLocation();
      if (paused) {
        var before = Motion.read(session);
        session.pausedInput(held, edges, p.x, p.y, p.x - 512, p.y - 384, 1);
        require(before.equals(Motion.read(session)) && !CombatEngine.getInstance().isPaused(), "Physics on pause");
      } else session.fly(held, edges, p.x, p.y, p.x - 512, p.y - 384, 1);
      if (directId != 0) return session.instruments(directId);
      session.followFlagship();
      return session.flagshipInstruments();
    }

    Instruments tap(int key) throws ReflectiveOperationException {
      return input(true, 0, key, key | 128);
    }
  }

  private static long run(MissionSelection plan) throws Exception {
    try (var scope = StandaloneBattle.open()) {
      Pilot pilot;
      if (plan == null) {
        var deployment = scope.start(42, 8000, List.of(new Placement(0, "hammerhead_Balanced", "A", 0, -400, 90),
            new Placement(1, "lasher_Standard", "B", 0, 400, 270)));
        int id = deployment.shipIds().getFirst();
        deployment.session().pilot(id);
        var enemy = CombatEngine.getInstance().getShips().stream().filter(s -> s.getOwner() == 1).findFirst().orElseThrow();
        pilot = new Pilot(deployment.session(), id, enemy);
      } else {
        var mission = scope.mission(42, plan);
        mission.deploy(List.of(new Entry(0, ""), new Entry(1, "")));
        var session = mission.start(false);
        session.followFlagship();
        pilot = new Pilot(session, 0, FleetOrders.member(0, 1).getShip());
      }
      var engine = CombatEngine.getInstance();
      var ship = engine.getPlayerShip();
      require(pilot.tap(21).selected() == 1, "Group 2 before first tick");
      for (int i = 0; i < 30; i++) pilot.input(false, 0);
      int target = CombatRegistry.registeredId(pilot.target);
      require(pilot.tap(13).target().id() == target && pilot.tap(17).onTarget(), "R/T");
      require(pilot.tap(32).autopilot() && !pilot.tap(32).autopilot(), "U");
      var deck = pilot.tap(20);
      require(deck.selected() == 0 && deck.groups().get(1).auto() !=
          pilot.input(true, 0, 14, 21, 149, 142).groups().get(1).auto(), "Group 1 and Ctrl+2");
      pilot.tap(9);
      require(ship.getShield().isOn(), "Shield");
      int held = 1 | (1 << 6) | (1 << 8); // W + Shift + LMB
      pilot.input(false, held, 0, 6, 8);
      float vy = ship.getVelocity().y;
      pilot.input(true, held);
      pilot.input(false, held);
      if (plan == null) require(ship.getVelocity().y > vy, "Held thrust on resume");
      pilot.input(true, 0); // Focus loss clears all held controls without release events.
      pilot.input(false, 0);
      if (plan == null) require(!ship.getEngineController().isAccelerating(), "Thrust stuck after focus loss");
      require(pilot.tap(13).target() == null, "Release target");
      if (plan != null) {
        engine.applyDamage(ship, ship.getLocation(), 1_000_000, DamageType.HIGH_EXPLOSIVE, 0, true, false, null);
        for (int i = 0; i < 10; i++) pilot.input(false, 0);
        require(!ship.isAlive() && pilot.tap(13).target().id() == target && pilot.tap(17).onTarget(), "Wreck R/T");
        require(pilot.tap(21).selected() == 0 && !pilot.tap(32).autopilot(), "Wreck took commands");
        require(pilot.input(false, 0, 13, 141).target() == null && pilot.input(false, 0, 13, 141).target().id() == target
            && pilot.input(false, 0, 17, 145).onTarget(), "Wreck R/T after resume");
      }
      return CombatRandom.fingerprint();
    }
  }

  public static void main(String[] args) {
    try {
      HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
      var plan = MissionSelection.preview(MissionSelection.definition("predatororprey"));
      long direct = run(null), mission = run(plan);
      require(run(null) == direct && run(plan) == mission, "Changed RNG on replay");
      HeadlessAgent.check();
      System.out.println("PASS paused controls direct=" + direct + " mission=" + mission);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
