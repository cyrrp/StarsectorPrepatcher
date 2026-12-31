import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.C.E;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.client.PilotLink.Control;
import com.starsector.prepatcher.headless.core.*;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

/** Drive the accepted RC10 mission with its HUD, check the result widget, replay without the HUD. */
public final class MissionReplayCheck {
  private static final long SEED = 42;
  private static final int LIMIT = 10 * 60 * CombatSession.TICKS_PER_SECOND;

  private static IdentityHashMap<FleetMember, Integer> scores(E result) {
    var scores = new IdentityHashMap<FleetMember, Integer>();
    for (var entry : result.OO0000()) scores.put(entry.o00000(), entry.Ò00000());
    return scores;
  }

  private static void compare(E stock, MissionResult dialog) {
    if (stock.Ó00000().getOwner() != dialog.Ó00000().getOwner() || stock.Ô00000().getOwner() != dialog.Ô00000().getOwner()
        || stock.Ö00000() != dialog.Ö00000()
        || Float.floatToRawIntBits(stock.ö00000()) != Float.floatToRawIntBits(dialog.ö00000())
        || !stock.õ00000().equals(dialog.õ00000()) || !stock.Ø00000().equals(dialog.Ø00000()))
      throw new AssertionError("Changed result summary");
    var expected = scores(stock);
    var actual = scores(dialog);
    // The result panel has no row for independently launched fighters.
    for (boolean first : new boolean[] {true, false}) {
      var before = first ? stock.Ó00000() : stock.Ô00000();
      var after = first ? dialog.Ó00000() : dialog.Ô00000();
      for (var member : before.getFleet().Ó00000())
        if (!Objects.equals(before.getFinalStatus(member), after.getFinalStatus(member))
            || !Objects.equals(expected.get(member), actual.get(member)))
          throw new AssertionError("Changed final status or points for " + member.getShipName());
    }
  }

  private static ByteBuffer deployable(FleetMission mission) {
    var fleet = CombatEngine.getInstance().getPlayerFleetManager();
    int points = fleet.getAvailableFleetPoints();
    var command = packet(DEPLOY, 8 * mission.fleet().size());
    for (var ship : fleet.getReserves()) {
      if (ship.isAlly() || !ship.canBeDeployedForCombat() || ship.getDeploymentPointsCost() > points) continue;
      command.putInt(mission.fleet().indexOf(ship)).putInt(0);
      points -= (int) ship.getDeploymentPointsCost();
    }
    return command.flip();
  }

  private static Control control(CombatEngine engine, int tick) {
    var player = engine.getPlayerShip();
    float x = player.getLocation().x, y = player.getLocation().y + 500;
    byte[] events = tick == 0 ? new byte[] {32, (byte) 160} : new byte[0]; // U
    if (tick == 90 || tick == 180) {
      for (var ship : engine.getShips()) {
        if (ship == player || ship.getOwner() != 0 || !ship.isAlive() || !ship.isTargetable() || ship.isFighter()) continue;
        x = ship.getLocation().x;
        y = ship.getLocation().y;
        events = tick == 90 ? new byte[] {13, (byte) 141, 17, (byte) 145} : new byte[] {13, (byte) 141}; // R,T / R
        break;
      }
    }
    int pressed = 0;
    for (byte key : events) if (key >= 0 && key < 32) pressed |= 1 << key;
    return new Control(tick + 1, 0, pressed, events, x, y, false, 0, x - 1024, y - 768, 2f);
  }

  private static void record(String id, BufferedWriter log) throws Exception {
    var preview = MissionSelection.preview(MissionSelection.definition(id)).encode();
    var selection = packet(SELECT, preview.remaining()).put(preview).flip();
    log.write(Play.journal(0, "M", selection));
    try (var scope = StandaloneBattle.open()) {
      PilotVisibility.begin();
      var mission = scope.mission(SEED, Play.selection(selection));
      var engine = CombatEngine.getInstance();
      if (mission.awaitingDeployment()) {
        var deploy = deployable(mission);
        log.write(Play.journal(0, "M", deploy));
        Play.deploy(mission, deploy);
      }
      var session = mission.start(false);
      var pilot = Play.replay(mission, session, log);
      var hud = new HudSnapshot(true);
      PilotStatuses.listen(hud::maintain);
      while (!pilot.finished() && session.tick() < LIMIT) {
        int tick = session.tick();
        if (tick > 0 && tick % 600 == 0 && !engine.getPlayerTaskManager().isInFullRetreat()) {
          var extra = deployable(mission);
          if (extra.remaining() > 4) {
            log.write(Play.journal(tick, "M", extra));
            pilot.action(extra);
          }
        }
        var target = session.flagshipInstruments().target();
        hud.capture(session.view().elapsed(), engine.getPlayerShip(), null, target == null ? 0 : target.id(), List.of());
        pilot.step(control(engine, tick));
      }
      boolean natural = pilot.finished();
      if (!natural) {
        for (int action : new int[] {ASK_EXIT, END}) {
          log.write(Play.journal(session.tick(), "M", signal(action)));
          pilot.action(signal(action));
        }
      }
      var data = HudSnapshot.results();
      log.write(Play.journal(session.tick(), "R", data));
      if (data.getInt() != RESULTS) throw new AssertionError("Missing results");
      var stock = engine.getResults();
      compare(stock, new MissionResult(data));
      System.out.printf("Mission %s natural=%b winner=%d score=%s%n", id, natural, stock.Ó00000().getOwner(), stock.ö00000());
    } finally {
      PilotStatuses.listen(null);
      PilotVisibility.end();
    }
  }

  public static void main(String[] args) {
    try {
      if (args.length == 0) throw new IllegalArgumentException("Pass mission ids");
      HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
      for (var id : args) {
        var journal = new StringWriter();
        try (var log = new BufferedWriter(journal)) { record(id, log); }
        try (var rows = new BufferedReader(new StringReader(journal.toString()))) {
          ReplayPilot.replay(new String[] {Long.toString(SEED)}, rows, rows.readLine());
          if (rows.readLine() != null) throw new AssertionError("Extra mission input");
        }
      }
      HeadlessAgent.check();
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
