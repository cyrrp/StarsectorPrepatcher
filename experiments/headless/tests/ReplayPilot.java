import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Replay the window, deployment, controls, combat and results on the original RC10 panels. */
public final class ReplayPilot {
  private static void window(String row, boolean first) throws ReflectiveOperationException {
    var size = row.split("\t");
    if ((size.length != 5 && size.length != 6) || !row.startsWith("0\tW\t")) throw new AssertionError("Expected initial window");
    int width = Integer.parseInt(size[2]), height = Integer.parseInt(size[3]);
    if (first) GameResources.initialWindow(width, height);
    else GameResources.screen(width, height);
    PanelCommands.textureUnits(Integer.parseInt(size[4]));
    PanelCommands.attributeLimit(size.length == 6 ? Integer.parseInt(size[5]) : 0);
  }

  static void load() throws Exception {
    ShipMaterials.select(true);
    HeadlessAgent.loadMenu(Files.readAllLines(Path.of("../order.txt")));
    // Esc selects its ship preview from unlocked Codex entries, consuming battle RNG.
    com.fs.starfarer.api.impl.codex.CodexDataV2.init();
  }

  static void replay(long seed, BufferedReader rows) throws Exception {
    var row = rows.readLine();
    if (row == null || !row.startsWith("0\tM\t")) throw new AssertionError("Expected mission selection");
    var action = ByteBuffer.wrap(java.util.Base64.getDecoder().decode(row.substring(4))).order(ByteOrder.LITTLE_ENDIAN);
    try (var scope = StandaloneBattle.open()) {
      var mission = scope.mission(seed, Play.selection(action));
      var engine = com.fs.starfarer.combat.CombatEngine.getInstance();
      engine.setStateToReturnTo(com.fs.starfarer.title.TitleScreenState.STATE_ID);
      try {
        new CampaignFlight(null, new PanelCommands(), null, rows, rows.readLine()).run(seed, mission);
        com.fs.state.AppDriver.getInstance().getSession().remove("missionResults");
        System.out.printf("PASS mission rng=%016x result=matched%n", CombatRandom.fingerprint());
      } catch (CampaignFlight.Stopped stopped) {
        System.out.println("PASS mission " + stopped.getMessage());
      }
    }
  }

  public static void main(String[] args) {
    try {
      long seed = Long.parseLong(args[0]);
      try (var rows = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
        var line = rows.readLine();
        if (line == null) throw new AssertionError("Empty pilot input");
        window(line, true);
        load();
        replay(seed, rows);
        while ((line = rows.readLine()) != null) {
          if (line.equals("0\tOWNER")) {
            // Deploy lazily builds CampaignUIPersistentData on a fresh sector.
            com.fs.starfarer.campaign.CampaignEngine.resetInstance();
            com.fs.starfarer.campaign.CampaignEngine.getInstance();
            line = rows.readLine();
          }
          window(line, false);
          replay(seed, rows);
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
