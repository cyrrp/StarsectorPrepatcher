import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.combat.MutableStat;
import java.util.ArrayList;
import java.util.List;

/** Exercise the real two-roll core assignment with and without a size-six market's hasCore flag. */
public final class WorldPolarisCheck {
  private static final String SITE = "data/scripts/util/PLSP_Util.addMarketplace(Ljava/lang/String;"
      + "Lcom/fs/starfarer/api/campaign/SectorEntityToken;ILjava/util/ArrayList;Ljava/util/ArrayList;"
      + "Ljava/util/ArrayList;FZZZ)Lcom/fs/starfarer/api/campaign/econ/MarketAPI;/draw";

  public static void main(String[] args) throws Exception {
    var type = new WorldCheck().route("data.scripts.util.PLSP_Util");
    var add = type.getMethod("addMarketplace", String.class, SectorEntityToken.class, int.class, ArrayList.class,
        ArrayList.class, ArrayList.class, float.class, boolean.class, boolean.class, boolean.class);
    var assigned = new ArrayList<String>();
    var buildings = new ArrayList<>(List.of("population", "megaport", "mining", "heavybatteries", "highcommand",
        "orbitalworks", "starfortress_high"));
    var market = WorldCheck.stub(MarketAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getTariff" -> new MutableStat(0f);
      case "getConditions" -> List.of();
      case "setPrimaryEntity", "setSurveyLevel", "setFactionId", "addIndustry" -> null;
      case "getIndustry" -> WorldCheck.stub(Industry.class, (obj, method, params) -> {
        if (method.getName().equals("setAICoreId")) assigned.add(a[0] + "=" + params[0]);
        else if (!method.getName().equals("setSpecialItem")) throw new AssertionError(method);
        return null;
      });
      default -> throw new AssertionError(m);
    });
    Global.setFactory(WorldCheck.stub(FactoryAPI.class, (p, m, a) -> market));
    var economy = WorldCheck.stub(EconomyAPI.class, (p, m, a) -> null);
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> economy));
    var token = WorldCheck.stub(SectorEntityToken.class, (p, m, a) -> switch (m.getName()) {
      case "getId", "getName" -> "PLSP_planet1";
      case "setMarket", "setFaction" -> null;
      default -> throw new AssertionError(m);
    });
    CampaignRandom.start(123456L);
    try {
      var rng = SimulationRandomStream.named(SimulationRandomStream.mix(123456L), SITE);
      for (int k = 0; k < 32; k++) {
        boolean cores = k % 2 == 1;
        assigned.clear();
        var result = add.invoke(null, "plsp", token, 6, null, buildings, null, .3f, cores, true, false);
        var expected = new ArrayList<String>();
        if (cores) for (String id : buildings) {
          var core = (float) rng.nextDouble() < 6 * .1f - .5f ? "alpha_core"
              : (float) rng.nextDouble() < 6 * .1f - .25f ? "beta_core" : "gamma_core";
          expected.add(id + "=" + core);
        }
        if (result != market || !expected.equals(assigned) || CampaignRandom.draws(SITE) != rng.calls())
          throw new AssertionError(assigned);
      }
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: Polaris market AI cores and conditional second draws");
  }
}
