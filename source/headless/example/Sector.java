import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.starsector.prepatcher.headless.core.CampaignRandom;
import com.starsector.prepatcher.headless.core.CampaignSession;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import java.nio.file.Files;
import java.nio.file.Path;

/** Create one private sector. Leave all dialogue and pause decisions to a host. */
public final class Sector {
  static CampaignSession start(long seed) throws Exception {
    var order = Files.readAllLines(Path.of("../order.txt"));
    var nex = order.contains("nexerelin");
    return HeadlessAgent.loadCampaign(order, seed, cc -> {
      cc.getPerson().getName().setFirst("Test");
      cc.setSectorSize(nex ? "normal" : "small");
      cc.setSectorAge(nex ? StarAge.OLD : StarAge.AVERAGE);
      cc.setWithTimePass(false);
      cc.setCampaignHelpEnabled(false);
      cc.addStartingFleetMember("lasher_Standard", FleetMemberType.SHIP);
      cc.getStartingCargo().addCrew(100);
      cc.getStartingCargo().addFuel(100);
      cc.getStartingCargo().addSupplies(100);
    }, Path.of("..").toRealPath());
  }

  public static void main(String[] args) {
    try {
      long seed = args.length < 1 ? 123456L : Long.parseLong(args[0]);
      int ticks = args.length < 2 ? 600 : Integer.parseInt(args[1]);
      if (ticks < 0 || args.length > 2) throw new IllegalArgumentException("Expected [seed [nonnegative ticks]]");
      var session = start(seed);
      try {
        var now = session.snapshot();
        while (now.tick() < ticks && now.stop() == CampaignSession.Stop.READY) now = session.step();
        HeadlessAgent.check();
        System.out.printf("Sector tick=%d stop=%s elapsedMs=%d inputs=%d full=%d draws=%d%n", now.tick(), now.stop(),
            now.elapsedMs(), now.marketInputs(), now.marketDeliveries(), CampaignRandom.draws());
      } finally {
        HeadlessAgent.finishCampaign();
      }
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(1);
    }
    System.exit(0);
  }
}
