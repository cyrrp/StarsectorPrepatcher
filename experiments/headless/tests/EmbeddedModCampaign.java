import com.fs.starfarer.api.Global;
import com.starsector.prepatcher.headless.compat.CampaignBudget;
import com.starsector.prepatcher.headless.compat.CampaignDialogs;
import com.starsector.prepatcher.headless.compat.CampaignEuropa;

/** The core-only host has no compile-time dependency on mod handlers. */
public final class EmbeddedModCampaign {
  public static void main(String[] args) {
    EmbeddedCampaign.run(CampaignDialogs::parse, session -> {
      if (Boolean.getBoolean("efStationKey"))
        CampaignEuropa.verify(Global.getSector(), session.snapshot().tick() == 0 ? "created" : "reloaded");
      CampaignBudget.start(session);
    }, CampaignBudget::report);
  }
}
