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
    var header = rows.readLine().split("\t");
    if (header[0].equals("W")) {
      GameResources.initialWindow(Integer.parseInt(header[1]), Integer.parseInt(header[2]));
      if (header.length == 4) PanelCommands.textureUnits(Integer.parseInt(header[3]));
      header = rows.readLine().split("\t", 3);
    }
    ShipMaterials.select();
    HeadlessAgent.loadMenu(Files.readAllLines(Path.of("../order.txt")));
    // Esc selects its ship preview from unlocked Codex entries, consuming battle RNG.
    com.fs.starfarer.api.impl.codex.CodexDataV2.init();
    while (header.length == 2 && header[0].equals("D")) {
      var file = CampaignPlay.slot(header[1]);
      if (!Files.isDirectory(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
          || !Files.isRegularFile(file.resolve("campaign.rng")))
        throw new AssertionError("Expected a private campaign slot " + header[1]);
      com.fs.starfarer.campaign.save.CampaignGameManager.class.getMethod("new", java.io.File.class)
          .invoke(null, file.toFile());
      header = rows.readLine().split("\t", 3);
    }
    CampaignSession session;
    boolean samplePointer = header[0].equals("N2") || header[0].equals("L2");
    if (header.length == 3 && header[0].equals(samplePointer ? "N2" : "N"))
      session = HeadlessAgent.startPlayerCampaign(Long.parseLong(header[1]),
          Base64.getDecoder().decode(header[2]), Path.of(".."));
    else if (header.length == 2 && header[0].equals(samplePointer ? "L2" : "L"))
      session = CampaignPlay.load(header[1]);
    else throw new AssertionError("Expected accepted character or private slot");
    try (var pilot = new CampaignPlay(session, samplePointer)) {
      CampaignSession.Snapshot snapshot = session.snapshot();
      String row = rows.readLine();
      if (row == null) throw new AssertionError("No campaign frames");
      boolean legacy = row.split("\t", -1).length == 11;
      if (legacy) System.err.println("Legacy campaign journal: pause under dialogs cannot be verified");
      while (true) {
        String actual = CampaignPlay.frame(snapshot, pilot.camera());
        if (legacy) actual = actual.substring(0, actual.lastIndexOf('\t'));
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
        if (row.startsWith(samplePointer ? "B2\t" : "B\t")) {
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
