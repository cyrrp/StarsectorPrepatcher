import static com.starsector.prepatcher.headless.core.FleetOrders.Action.*;

import com.fs.starfarer.api.combat.DamageType;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatFleetManager;
import com.fs.starfarer.combat.entities.Ship;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.FleetOrders;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.MissionSelection;
import com.starsector.prepatcher.headless.core.PilotMessages;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import com.starsector.prepatcher.headless.core.FleetMission.Entry;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Compare a full transfer with and without a HUD, including the lock on the surviving wingman. */
public final class MissionTransferCheck {
  private record Result(int ticks, int transfer, ByteBuffer report) {}

  private static Result run(MissionSelection plan, long[] rng, boolean observe) throws Exception {
    try (var scope = StandaloneBattle.open()) {
      var hud = observe ? new HudSnapshot(true) : null;
      var icons = new ArrayList<Object>();
      if (observe) PilotMessages.listen((priority, parts) -> {
        hud.message(priority, parts);
        for (var part : parts)
          if (part instanceof FleetMember || part instanceof Ship || part instanceof CombatFleetManager.O0)
            icons.add(part);
      });
      var mission = scope.mission(42, plan);
      mission.deploy(List.of(new Entry(0, ""), new Entry(1, "")));
      var session = mission.start(false);
      var ce = CombatEngine.getInstance();
      var flagship = ce.getPlayerShip();
      var target = FleetOrders.member(0, 1).getShip();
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
        // ShipInfo clears the lock first. CombatState leaves target view on the next frame.
        if (tick == 121 && (flagship.getShipTarget() != null || !ce.getCombatUI().isViewOnTarget()))
          throw new AssertionError("Wrong lock transition on the transfer hint");
        if (tick == 122 && ce.getCombatUI().isViewOnTarget())
          throw new AssertionError("Target camera survived the previous lock");
        if (tick == 90 || tick == 122) {
          var at = target.getLocation();
          session.pausedInput(0, new byte[] {13, (byte) 141, 17, (byte) 145},
              at.x, at.y, at.x - 1024, at.y - 768, 2f);
        }
        if ((tick == 119 || tick == 239)
            && (flagship.getShipTarget() != target || !session.flagshipInstruments().onTarget()))
          throw new AssertionError("Lost R/T lock at " + tick);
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
      if (observe && (!icons.contains(mission.fleet().get(0)) || !icons.contains(mission.fleet().get(2))
          || !icons.contains(flagship) || icons.stream().noneMatch(CombatFleetManager.O0.class::isInstance)))
        throw new AssertionError("Missing deployment, reinforcement, loss or retreat message");
      return new Result(session.tick(), transfer, HudSnapshot.results());
    } finally {
      PilotMessages.listen(null);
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
