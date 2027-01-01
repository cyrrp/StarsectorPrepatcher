import com.starsector.prepatcher.headless.core.CampaignCapture;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.PanelCommands;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

/** Replay a trusted private session without a window, publication of materials or sampling the world. */
public final class ReplayCampaign {
  private static void run(BufferedReader rows) throws Exception {
    if (System.getProperty("headless.savesDir") != null)
      throw new IllegalStateException("Campaign replay requires private saves");
    var window = rows.readLine().split("\t");
    if ((window.length != 4 && window.length != 5) || !window[0].equals("W")) throw new AssertionError("Expected initial client dimensions");
    GameResources.initialWindow(Integer.parseInt(window[1]), Integer.parseInt(window[2]));
    PanelCommands.textureUnits(Integer.parseInt(window[3]));
    PanelCommands.attributeLimit(window.length == 5 ? Integer.parseInt(window[4]) : 0);
    ShipMaterials.select(true);
    HeadlessAgent.loadMenu(Files.readAllLines(Path.of("../order.txt")));
    // Check the effective RC10 path before any recorded title action, including Delete.
    var saves = Path.of("..").toRealPath().resolve("saves");
    if (!Path.of(com.fs.starfarer.settings.StarfarerSettings.oÓ0000()).toRealPath().equals(saves))
      throw new IllegalStateException("Unexpected RC10 replay save directory");
    var header = rows.readLine().split("\t");
    while (header.length == 2 && header[0].equals("D")) {
      var file = CampaignPlay.slot(header[1]);
      if (!Files.isDirectory(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
          || !Files.isRegularFile(file.resolve("campaign.rng")))
        throw new AssertionError("Expected a private campaign slot " + header[1]);
      com.fs.starfarer.campaign.save.CampaignGameManager.class.getMethod("new", java.io.File.class)
          .invoke(null, file.toFile());
      header = rows.readLine().split("\t");
    }
    CampaignSession session;
    if (header[0].equals("N4") || header[0].equals("N3")) {
      var choice = CreationJournal.replay(header, rows);
      session = HeadlessAgent.startPlayerCampaign(choice, Path.of(".."));
    } else if (header.length == 2 && header[0].equals("L2")) {
      com.fs.starfarer.api.impl.codex.CodexDataV2.init();
      session = CampaignPlay.load(header[1]);
    } else throw new AssertionError("Expected accepted New Game choices or private slot");
    try (var pilot = new CampaignPlay(session)) {
      CampaignSession.Snapshot snapshot = session.snapshot();
      String row = rows.readLine();
      if (row == null) throw new AssertionError("No campaign frames");
      while (true) {
        String actual = CampaignPlay.frame(snapshot, pilot.camera());
        if (!actual.equals(row)) throw new AssertionError("Campaign divergence\nrecorded " + row + "\nreplayed " + actual);
        if (pilot.titleReady()) {
          if (rows.readLine() != null) throw new AssertionError("Unexpected input after title transition");
          break;
        }
        String[] f = row.split("\t", 6);
        pilot.replayView(new CampaignCapture.Camera(Float.parseFloat(f[2]), Float.parseFloat(f[3]),
            Float.parseFloat(f[4])));
        String prefix = "I\t" + snapshot.tick() + "\t";
        while ((row = rows.readLine()) != null && row.startsWith(prefix)) {
          var bytes = Base64.getDecoder().decode(row.substring(prefix.length()));
          pilot.controls(ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN));
        }
        // A successor frame is the commit point for the preceding input batch.
        if (row == null) break;
        snapshot = pilot.advance();
        if (row.startsWith("B2\t")) {
          try {
            snapshot = pilot.replayFight(rows, row);
          } catch (CampaignFlight.Stopped stopped) {
            if (rows.readLine() != null) throw new AssertionError("Unexpected input after battle exit");
            System.out.println("PASS campaign through interrupted battle: " + stopped.getMessage());
            return;
          }
          row = rows.readLine();
          if (row == null) break;
        }
      }
      System.out.println("PASS campaign frames=" + (snapshot.tick() + 1) + " time=" + snapshot.elapsedMs()
          + " stop=" + snapshot.stop() + " plugin=" + snapshot.plugin());
    } finally {
      HeadlessAgent.finishCampaign();
    }
  }

  public static void main(String[] args) {
    try (var rows = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
      run(rows);
    } catch (Throwable problem) {
      problem.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
