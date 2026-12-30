import com.starsector.prepatcher.headless.compat.CampaignBudget;
import com.starsector.prepatcher.headless.compat.CampaignDialogs;

/** The core-only host has no compile-time dependency on mod handlers. */
public final class EmbeddedModCampaign {
  public static void main(String[] args) {
    EmbeddedCampaign.run(CampaignDialogs::parse, CampaignBudget::start, CampaignBudget::report);
  }
}
