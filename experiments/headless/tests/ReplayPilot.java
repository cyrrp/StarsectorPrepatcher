import com.starsector.prepatcher.headless.client.PilotLink.Control;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reapply accepted controls at their simulation ticks, without a socket, materials or event subscription. */
public final class ReplayPilot {
  public static void main(String[] args) {
    try {
      long seed = Long.parseLong(args[0]);
      int ticks;
      long rng;
      HeadlessAgent.loadPilot(Files.readAllLines(Path.of("../order.txt")));
      try (var scope = StandaloneBattle.open();
          var rows = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
        java.nio.ByteBuffer variant = null;
        if (args.length == 5 && args[4].equals("refit"))
          variant = java.nio.ByteBuffer.wrap(rows.readLine().getBytes(StandardCharsets.UTF_8));
        var mission = Play.deploy(scope, seed, args[1], args[2], Float.parseFloat(args[3]), false, variant);
        var actual = new StringWriter();
        var output = new BufferedWriter(actual);
        var pilot = new Play(mission, null, null, output);
        var battle = mission.session();
        for (String line; (line = rows.readLine()) != null;) {
          var fields = line.split("\t", -1);
          int tick = battle.tick() + 1;
          if ((fields.length != 13 && fields.length != 16) || !fields[4].startsWith("P") || Integer.parseInt(fields[0]) != tick)
            throw new AssertionError("Expected pilot tick " + tick);
          var control =
              new Control(Integer.parseInt(fields[1]), Integer.parseInt(fields[2]), Integer.parseInt(fields[3]),
                  java.util.HexFormat.of().parseHex(fields[4].substring(1)), Float.parseFloat(fields[5]), Float.parseFloat(fields[6]), false, 0,
                  fields.length == 16 ? Float.parseFloat(fields[13]) : 0,
                  fields.length == 16 ? Float.parseFloat(fields[14]) : 0,
                  fields.length == 16 ? Float.parseFloat(fields[15]) : 0);
          pilot.step(control);
          output.flush();
          if (battle.tick() != tick || !(line + "\n").equals(actual.toString())) throw new AssertionError(
              "Pilot divergence at tick " + tick + "\nrecorded " + line + "\nreplayed " + actual);
          actual.getBuffer().setLength(0);
        }
        ticks = battle.tick();
        if (ticks == 0) throw new AssertionError("Empty pilot input");
        rng = CombatRandom.fingerprint();
      }
      HeadlessAgent.check();
      System.out.printf("PASS pilot ticks=%d rng=%016x%n", ticks, rng);
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
