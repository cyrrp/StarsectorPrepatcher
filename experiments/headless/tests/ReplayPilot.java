import com.starsector.prepatcher.headless.client.PilotLink.Control;
import com.starsector.prepatcher.headless.client.MissionProtocol;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Replay accepted pilot controls and recorded RC10 mission frames without a window. */
public final class ReplayPilot {
  private static ByteBuffer action(String row, int tick) {
    String prefix = tick + "\tM\t";
    if (row == null || !row.startsWith(prefix)) throw new AssertionError("Expected mission command at " + tick);
    return ByteBuffer.wrap(java.util.Base64.getDecoder().decode(row.substring(prefix.length()))).order(ByteOrder.LITTLE_ENDIAN);
  }

  static void replay(String[] args, BufferedReader rows, String first) throws Exception {
    replay(args, rows, first, false);
  }

  private static void replay(String[] args, BufferedReader rows, String first, boolean panels) throws Exception {
    long seed = Long.parseLong(args[0]);
    if (first.startsWith("0\tW\t")) {
      var size = first.split("\t");
      GameResources.screen(Integer.parseInt(size[2]), Integer.parseInt(size[3]));
      first = rows.readLine();
    }
    try (var scope = StandaloneBattle.open()) {
      var actual = new StringWriter();
      var output = new BufferedWriter(actual);
      Play pilot;
      CombatSession battle;
      if (args.length == 1) {
        var mission = scope.mission(seed, Play.selection(action(first, 0)));
        if (panels) {
          var engine = com.fs.starfarer.combat.CombatEngine.getInstance();
          engine.setStateToReturnTo(com.fs.starfarer.title.TitleScreenState.STATE_ID);
          try {
            new CampaignFlight(null, new PanelCommands(), null, rows, rows.readLine()).run(seed, mission);
            com.fs.state.AppDriver.getInstance().getSession().remove("missionResults");
            System.out.printf("PASS mission rng=%016x result=matched%n", CombatRandom.fingerprint());
          } catch (CampaignFlight.Stopped stopped) {
            System.out.println("PASS mission " + stopped.getMessage());
          }
          return;
        }
        if (mission.awaitingDeployment()) {
          String deployment;
          while ((deployment = rows.readLine()) != null) {
            var command = action(deployment, 0);
            if (command.getInt(0) != MissionProtocol.WINDOW) break;
            Play.resize(command);
          }
          if (deployment == null) {
            System.out.printf("PASS pilot ticks=0 rng=%016x awaiting deployment%n", CombatRandom.fingerprint());
            return;
          }
          Play.deploy(mission, action(deployment, 0));
        }
        battle = mission.start(false);
        pilot = Play.replay(mission, battle, output);
      } else {
        ByteBuffer variant = null;
        if (args.length == 5 && args[4].equals("refit")) {
          variant = ByteBuffer.wrap(first.getBytes(StandardCharsets.UTF_8));
          first = rows.readLine();
        }
        var deployment = Play.deploy(scope, seed, args[1], args[2], Float.parseFloat(args[3]), false, variant);
        pilot = new Play(deployment, null, null, output);
        battle = deployment.session();
      }
      String line = args.length == 1 ? rows.readLine() : first;
      // An interrupted mission may have only the accepted briefing, deployment and map orders.
      boolean applied = args.length == 1;
      for (; line != null; line = rows.readLine()) {
        var fields = line.split("\t", -1);
        if (fields.length == 3 && fields[1].equals("R")) {
          if (!pilot.finished() || !(line + "\n").equals(Play.journal(battle.tick(), "R", HudSnapshot.results())))
            throw new AssertionError("Changed mission result at " + battle.tick());
          break;
        }
        if (pilot.finished()) throw new AssertionError("Unexpected input after combat");
        if (fields.length == 3 && fields[1].equals("M")) {
          pilot.action(action(line, battle.tick()));
          continue;
        }
        if (fields.length != 13 && fields.length != 16) throw new AssertionError("Invalid pilot input");
        boolean paused = fields[4].startsWith("I");
        int tick = battle.tick() + (paused ? 0 : 1);
        if ((!paused && !fields[4].startsWith("P")) || Integer.parseInt(fields[0]) != tick)
          throw new AssertionError("Expected pilot tick " + tick);
        var control =
            new Control(Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]),
                java.util.HexFormat.of().parseHex(fields[4].substring(1)), Float.parseFloat(fields[5]), Float.parseFloat(fields[6]), paused, 0,
                fields.length == 16 ? Float.parseFloat(fields[13]) : 0,
                fields.length == 16 ? Float.parseFloat(fields[14]) : 0,
                fields.length == 16 ? Float.parseFloat(fields[15]) : 0);
        pilot.step(control);
        applied = true;
        output.flush();
        if (battle.tick() != tick || !(line + "\n").equals(actual.toString())) throw new AssertionError(
            "Pilot divergence at tick " + tick + "\nrecorded " + line + "\nreplayed " + actual);
        actual.getBuffer().setLength(0);
      }
      if (line == null && (!applied || pilot.finished())) throw new AssertionError("Incomplete pilot input");
      System.out.printf("PASS pilot ticks=%d rng=%016x%s%n", battle.tick(), CombatRandom.fingerprint(),
          line == null ? "" : " result=matched");
    }
  }

  public static void main(String[] args) {
    try {
      try (var rows = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
        var line = rows.readLine();
        if (line == null) throw new AssertionError("Empty pilot input");
        if (line.startsWith("0\tW\t")) {
          var size = line.split("\t");
          GameResources.initialWindow(Integer.parseInt(size[2]), Integer.parseInt(size[3]));
          if (size.length == 5) PanelCommands.textureUnits(Integer.parseInt(size[4]));
        }
        boolean panels = false;
        if (args.length == 1) {
          if (line.startsWith("0\tW\t")) line = rows.readLine();
          if (line == null) throw new AssertionError("Missing pilot input");
          // B follows the accepted mission selection in journals with owner-side panels.
          rows.mark(1);
          panels = rows.read() == 'B';
          rows.reset();
        }
        var order = Files.readAllLines(Path.of("../order.txt"));
        if (panels) {
          ShipMaterials.select();
          HeadlessAgent.loadMenu(order);
          // Esc selects its ship preview from unlocked Codex entries, consuming battle RNG.
          com.fs.starfarer.api.impl.codex.CodexDataV2.init();
        } else HeadlessAgent.loadPilot(order);
        do {
          replay(args, rows, line, panels);
        } while ((line = rows.readLine()) != null);
      }
      HeadlessAgent.check();
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
