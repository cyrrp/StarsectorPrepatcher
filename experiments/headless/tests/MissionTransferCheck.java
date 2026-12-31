import static com.starsector.prepatcher.headless.core.FleetOrders.Action.*;

import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.MissionSelection;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.FleetMission.Entry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** A HUD read while the original flagship is alive must not change its later transfer as a wreck. */
public final class MissionTransferCheck {
  private record Result(int ticks, int transfer, ByteBuffer report) {}

  private static Result run(MissionSelection plan, long[] rng, boolean observe) throws Exception {
    try (var scope = StandaloneBattle.open()) {
      var mission = scope.mission(42, plan);
      mission.deploy(List.of(new Entry(0, ""), new Entry(1, "")));
      var session = mission.start(false);
      var ce = CombatEngine.getInstance();
      var flagship = ce.getPlayerShip();
      var target = FleetOrders.member(0, 1).getShip();
      var hud = observe ? new HudSnapshot(true) : null;
      int transfer = -1;
      while (!ce.isCombatOver() && session.tick() < rng.length) {
        int tick = session.tick();
        if (tick == 60) mission.deploy(List.of(new Entry(2, ""), new Entry(3, "")));
        if (tick == 120) ce.applyDamage(flagship, flagship.getLocation(), 1_000_000, DamageType.HIGH_EXPLOSIVE,
            0, true, false, null);
        if (tick == 240) FleetOrders.apply(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(TRANSFER.ordinal()).putInt(1).putInt(1).flip());
        session.followFlagship();
        var ship = ce.getPlayerShip();
        if (ship == target && transfer < 0) {
          transfer = tick;
          FleetOrders.apply(ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
              .putInt(AUTOPILOT.ordinal()).putInt(1).putInt(RETREAT.ordinal()).putInt(0).flip());
        }
        if (observe) hud.capture(session.view().elapsed(), ship, null, 0, List.of());
        var p = ship.getLocation();
        session.fly(0, new byte[0], p.x, p.y + 200, p.x - 1024, p.y - 768, 2f);
        if (!observe) rng[tick] = CombatRandom.fingerprint();
        else if (rng[tick] != CombatRandom.fingerprint()) throw new AssertionError("Changed RNG at " + session.tick());
      }
      if (!ce.isCombatOver() || flagship.isAlive() || transfer < 0) throw new AssertionError("Missing loss or transfer");
      return new Result(session.tick(), transfer, HudSnapshot.results());
    }
  }

  public static void main(String[] args) {
    try {
      HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
      var plan = MissionSelection.preview(MissionSelection.definition("predatororprey"));
      var rng = new long[10000];
      var expected = run(plan, rng, false);
      if (!expected.equals(run(plan, rng, true))) throw new AssertionError("Changed transfer or final report");
      System.out.println("PASS transfer=" + expected.transfer() + " ticks=" + expected.ticks());
      HeadlessAgent.check();
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
