import static com.fs.starfarer.api.input.InputEventType.*;
import static com.starsector.prepatcher.headless.client.MissionProtocol.*;

import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.combat.C.E;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.api.input.InputEventType;
import com.fs.starfarer.title.TitleScreenState;
import com.starsector.prepatcher.headless.core.*;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

/** Play the stock deployment, flight and exit panels, then replay every input and check RC10's report. */
public final class MissionReplayCheck {
  private static final long SEED = 42;
  private static final int LIMIT = 10 * 60 * CombatSession.TICKS_PER_SECOND;

  private static IdentityHashMap<FleetMember, Integer> scores(E result) {
    var scores = new IdentityHashMap<FleetMember, Integer>();
    for (var entry : result.OO0000()) scores.put(entry.o00000(), entry.Ò00000());
    return scores;
  }

  private static void compare(E stock, ByteBuffer result) {
    if (result.getInt() != stock.Ó00000().getOwner()
        || Float.floatToRawIntBits(result.getFloat()) != Float.floatToRawIntBits(stock.ö00000())
        || !stock.õ00000().equals(text(result)) || !stock.Ø00000().equals(text(result)))
      throw new AssertionError("Changed result summary");
    var expected = scores(stock);
    // The stock result has no row for independently launched fighters.
    for (var side : List.of(stock.Ó00000(), stock.Ô00000())) {
      var members = side.getFleet().Ó00000();
      if (members.size() != result.getInt()) throw new AssertionError("Changed final roster");
      for (var member : members) {
        if (!Objects.equals(side.getFinalStatus(member), text(result))
            || expected.getOrDefault(member, Integer.MIN_VALUE) != result.getInt())
          throw new AssertionError("Changed final status or points for " + member.getShipName());
      }
    }
    if (result.hasRemaining()) throw new AssertionError("Trailing result data");
  }

  // At 1024 x 768 the deployment Auto button is at (664,189) in RC10 coordinates.
  private static final class Controls implements CampaignFlight.Input {
    private int x = 512, y = 384;
    private float cameraX, cameraY;
    private int deploy = -1, nextReserves = 600, exit = -1, results = -1;
    private boolean autopilot;

    private ByteBuffer packetFor(int count) {
      return packet(CAMPAIGN_FLIGHT, 24 + count * 24)
          .putInt(0).putInt(x).putInt(y).putFloat(cameraX).putFloat(cameraY).putFloat(1536);
    }

    private void event(ByteBuffer b, InputEventType type, int value, char ch) {
      b.put((byte) type.ordinal()).put((byte) 0).putChar(ch).putInt(x).putInt(y).putInt(value).putLong(0);
    }

    private ByteBuffer keys(int... codes) {
      var b = packetFor(2 * codes.length);
      for (int code : codes) {
        char ch = switch (code) {
          case 1 -> 27; case 15 -> '\t'; case 28 -> '\r'; case 57 -> ' ';
          case 19 -> 'r'; case 20 -> 't'; case 22 -> 'u'; case 34 -> 'g';
          default -> throw new AssertionError(code);
        };
        event(b, KEY_DOWN, code, ch);
        event(b, KEY_UP, code, '\0');
      }
      return b.flip();
    }

    private ByteBuffer click(int frame, int buttonX, int buttonY) {
      x = buttonX;
      y = buttonY;
      var b = packetFor(1);
      switch (frame) {
        case 0 -> event(b, MOUSE_MOVE, -1, '\0');
        case 4 -> event(b, MOUSE_DOWN, 0, '\0');
        case 6 -> event(b, MOUSE_UP, 0, '\0');
        default -> { return null; }
      }
      return b.flip();
    }

    private boolean hasReserves(CombatEngine engine) {
      if (engine.getPlayerTaskManager().isInFullRetreat()) return false;
      var fleet = engine.getPlayerFleetManager();
      int points = fleet.getAvailableFleetPoints();
      for (var unit : fleet.getReserves())
        if (!unit.isAlly() && unit.canBeDeployedForCombat() && unit.getDeploymentPointsCost() <= points) return true;
      return false;
    }

    @Override public ByteBuffer read(int frame, CampaignCombat ui, int tick) {
      if (frame == 0) return packet(PANEL_INFO, 16).putInt(8).putInt(1).putInt(x).putInt(y).flip();
      if (frame > LIMIT + 12000) throw new AssertionError("Battle did not advance at tick " + tick);
      var engine = CombatEngine.getInstance();
      var player = engine.getPlayerShip();
      cameraX = player.getLocation().x;
      cameraY = player.getLocation().y + 500;
      if (ui.dialog() && (exit >= 0 ? frame - exit > 80 : engine.isCombatOver())) {
        if (results < 0) results = frame;
        if (frame - results > 180) throw new AssertionError("Results did not close at tick " + tick);
        return click(frame - results - 50, 510, 30);
      }
      if (tick >= LIMIT) {
        if (exit < 0) {
          exit = frame;
          return keys(1);
        }
        if (frame - exit > 240) throw new AssertionError("Exit dialog did not close");
        // End mission opens a second confirmation on an unfinished fight.
        if (frame - exit == 80) return keys(28);
        return click(frame - exit - 35, 634, 301);
      }
      if (ui.opening() || deploy >= 0 && ui.dialog()) {
        if (deploy < 0) deploy = frame;
        int age = frame - deploy;
        if (age > 180) throw new AssertionError("Deployment did not close at tick " + tick);
        if (age == 70) return keys(28);
        if (age == 130 && !ui.opening()) return keys(1);
        return click(age - 36, 664, 189);
      }
      deploy = -1;
      if (ui.map()) return keys(15);
      if (ui.paused()) return keys(57);
      x = 512;
      y = 384;
      if (!autopilot) {
        autopilot = true;
        return keys(22);
      }
      if (tick >= nextReserves) {
        nextReserves += 600;
        if (hasReserves(engine)) {
          deploy = frame;
          return keys(34);
        }
      }
      if (tick == 90 || tick == 180) {
        for (var ship : engine.getShips()) {
          if (ship == player || ship.getOwner() != 0 || !ship.isAlive() || !ship.isTargetable() || ship.isFighter()) continue;
          cameraX = ship.getLocation().x;
          cameraY = ship.getLocation().y;
          return tick == 90 ? keys(19, 20) : keys(19);
        }
      }
      return packetFor(0).flip();
    }
  }

  private static void record(String id, BufferedWriter log) throws Exception {
    var preview = MissionSelection.preview(MissionSelection.definition(id)).encode();
    var selection = packet(SELECT, preview.remaining()).put(preview).flip();
    log.write(Play.journal(0, "M", selection));
    try (var scope = StandaloneBattle.open()) {
      var mission = scope.mission(SEED, Play.selection(selection));
      var engine = CombatEngine.getInstance();
      engine.setStateToReturnTo(TitleScreenState.STATE_ID);
      var controls = new Controls();
      new CampaignFlight(null, new PanelCommands(), log, null, null).run(SEED, mission, controls);
      var stock = engine.getResults();
      var data = BattlePackets.results(stock);
      if (data.getInt() != RESULTS) throw new AssertionError("Missing results");
      compare(stock, data);
      com.fs.state.AppDriver.getInstance().getSession().remove("missionResults");
      System.out.printf("Mission %s natural=%b winner=%d score=%s%n", id, controls.exit < 0, stock.Ó00000().getOwner(), stock.ö00000());
    }
  }

  public static void main(String[] args) {
    try {
      if (args.length == 0) throw new IllegalArgumentException("Pass mission ids");
      GameResources.initialWindow(1024, 768);
      PanelCommands.textureUnits(8);
      ReplayPilot.load();
      for (var id : args) {
        // The first Deploy lazily creates CampaignUIPersistentData. Start each
        // independent journal and its replay with an equally fresh sector.
        CampaignEngine.setInstance(new CampaignEngine());
        var journal = new StringWriter();
        try (var log = new BufferedWriter(journal)) { record(id, log); }
        CampaignEngine.setInstance(new CampaignEngine());
        try (var rows = new BufferedReader(new StringReader(journal.toString()))) {
          ReplayPilot.replay(SEED, rows);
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
