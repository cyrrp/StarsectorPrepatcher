import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.nio.file.Files;
import java.nio.file.Path;

/** Host a new RC10 sector with only the library agent and the private Prepatcher build. */
public final class EmbeddedCampaign {
  private static void character(CharacterCreationData cc, boolean nex) {
    cc.getPerson().getName().setFirst("Test");
    cc.setSectorSize(nex ? "normal" : "small");
    cc.setSectorAge(nex ? StarAge.OLD : StarAge.AVERAGE);
    cc.setWithTimePass(false);
    cc.setCampaignHelpEnabled(false);
    cc.addStartingFleetMember("lasher_Standard", FleetMemberType.SHIP);
    cc.getStartingCargo().addCrew(100);
    cc.getStartingCargo().addFuel(100);
    cc.getStartingCargo().addSupplies(100);
  }

  private static void run() throws Exception {
    var order = Files.readAllLines(Path.of("../order.txt"));
    var session = HeadlessAgent.loadCampaign(order, 123456L, cc -> character(cc, order.contains("nexerelin")));
    try (var writer = new SectorWriter(Path.of("../sector.tsv"))) {
      var now = session.snapshot();
      while (true) {
        long before = CampaignRandom.draws();
        writer.commit(session.view(), now.tick() == 0 ? "initial" : "advance");
        if (CampaignRandom.draws() != before) throw new AssertionError("Sector view changed a stream");
        if (now.stop() != CampaignSession.Stop.READY || now.tick() == 600) break;
        now = session.step();
      }
      HeadlessAgent.check();
      if (now.elapsedMs() != now.tick() * 144000L) throw new AssertionError("Sector clock");
      System.out.printf("Sector tick=%d stop=%s elapsedMs=%d inputs=%d full=%d draws=%d%n", now.tick(), now.stop(),
          now.elapsedMs(), now.marketInputs(), now.marketDeliveries(), CampaignRandom.draws());
    } finally {
      HeadlessAgent.finishCampaign();
    }
  }

  public static void main(String[] args) {
    try {
      run();
      System.exit(0);
    } catch (Throwable ex) {
      ex.printStackTrace();
      System.exit(1);
    }
  }
}
