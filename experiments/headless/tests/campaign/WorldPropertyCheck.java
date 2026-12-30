import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.util.*;
import landlordsector.MarketListings;
import landlordsector.Listing;
import landlordsector.Portfolio;

/** Exercise the mod's real sale loop and both listing branches with fixed, priced inventory. */
public final class WorldPropertyCheck extends ClassLoader {
  private static SimulationRandomStream listings;
  private static int rolls, grows;

  public static MarketListings roll(MarketAPI market, Random source) {
    rolls++;
    var result = new MarketListings();
    for (int i = 0; i < 10; i++) result.list().add(new Listing());
    verify(source);
    return result;
  }

  public static void grow(MarketAPI market, MarketListings stock, Random source) {
    grows++;
    verify(source);
  }

  private static void verify(Random source) {
    if (source.nextLong() != new Random(listings.nextLong()).nextLong()) throw new AssertionError();
  }

  public static float listingValue(MarketAPI market, Listing listing) {
    return 10000f;
  }

  private Class<?> route(String name) throws Exception {
    byte[] source;
    try (var in = getResourceAsStream(name + ".class")) {
      source = in.readAllBytes();
    }
    var bytes = CampaignRandomCalls.apply(this, name, source);
    if (bytes == null) {
      if (!name.equals("landlordsector/MonthlyTick$1")) throw new AssertionError(name);
      bytes = source;
    }
    var cf = ClassFile.of();
    var out = cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethodBodies((b, op) -> {
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("landlordsector/MarketRules")
          && Set.of("roll", "grow", "listingValue").contains(i.name().stringValue()))
        b.invokestatic(ClassDesc.of("WorldPropertyCheck"), i.name().stringValue(), i.typeSymbol());
      else b.with(op);
    }));
    return defineClass(null, out, 0, out.length);
  }

  private static void run() throws Exception {
    var loader = new WorldPropertyCheck();
    var rules = loader.route("landlordsector/MarketRules");
    loader.route("landlordsector/MonthlyTick$1");
    var type = loader.route("landlordsector/MonthlyTick");
    var run = type.getDeclaredMethod("runOwnColonies", Portfolio.class, MonthlyReport.class, MonthlyReport.FDNode.class,
        List.class);
    run.setAccessible(true);
    var faction = WorldCheck.stub(FactionAPI.class, (p, m, args) -> "player");
    var market = WorldCheck.stub(MarketAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getName", "getId" -> "test";
      case "isPlayerOwned", "isInEconomy" -> true;
      case "isHidden", "isPlanetConditionMarketOnly" -> false;
      case "getSize" -> 5;
      case "getFaction" -> faction;
      default -> throw new AssertionError(m);
    });
    var data = new HashMap<String, Object>();
    var economy = WorldCheck.stub(EconomyAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getMarket" -> market;
      case "getMarketsCopy" -> List.of(market);
      default -> throw new AssertionError(m);
    });
    var clock = WorldCheck.stub(CampaignClockAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getTimestamp" -> 1L;
      case "getElapsedDaysSince" -> 1f;
      default -> throw new AssertionError(m);
    });
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getClock" -> clock;
      case "getPersistentData" -> data;
      case "getEconomy" -> economy;
      default -> throw new AssertionError(m);
    }));
    for (boolean reload : List.of(false, true)) {
      data.clear();
      CampaignRandom.start(3L);
      if (reload) CampaignRandom.enterReload();
      try {
        var listener = type.getConstructor().newInstance();
        CampaignRandom.enterSimulation();
        listings = SimulationRandomStream.named(SimulationRandomStream.mix(~3L),
            "landlordsector/MarketRules.listings(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;)"
                + "Llandlordsector/MarketListings;/new");
        var report = new MonthlyReport();
        var portfolio = Portfolio.get();
        var root = report.getNode("landlordsector_real_estate");
        // Seed 3 at 15% produces three purchases when created and four on reload.
        int sold = reload ? 4 : 3;
        run.invoke(listener, portfolio, report, root, new ArrayList<>());
        var remaining = (MarketListings) rules.getMethod("listings", MarketAPI.class).invoke(null, market);
        if (remaining.list().size() != 10 - sold || portfolio.npcHomes("test").size() != sold
            || report.getNode(root, "sales_test").income != 5000f * sold
            || report.getNode(root, "tax_test").income != 50f * sold)
          throw new AssertionError("sold " + sold);
        System.out.println("PASS: Landlord reload=" + reload + " sold=" + sold);
      } finally {
        CampaignRandom.finish(null);
      }
    }
    if (rolls != 2 || grows != 2) throw new AssertionError();
  }

  public static void main(String[] args) throws Exception {
    var old = Global.getSector();
    try {
      run();
    } finally {
      Global.setSector(old);
    }
  }
}
