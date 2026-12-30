import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.Misc;
import data.kaysaar.aotd.tot.scripts.trade.contracts.AoTDTradeContract;
import data.kaysaar.aotd.tot.scripts.trade.manager.AoTDTradeManager;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.*;

/** Exercise the fork's actual offer seed and AI core reward rolls with no loaded sector. */
public final class WorldOffersCheck extends ClassLoader {
  private static final String CONTRACTS = "data/kaysaar/aotd/tot/scripts/trade/contracts/";
  private static final String CORE = "rewards/contract/AICoreReward";
  private static final String BROWSER = "AoTDTradeContractBrowserCreator";

  private Class<?> route(String path, Set<String> methods) throws Exception {
    String name = CONTRACTS + path;
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(this, name, source);
    if (methods.isEmpty()) {
      if (out != null) throw new AssertionError("Unexpected UI path");
      return null;
    }
    if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null)
      throw new AssertionError(name);
    var sites = new ArrayList<String>();
    for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var op : m.code().get())
      if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
        if (!i.name().equalsString("direct")) throw new AssertionError("Unexpected route " + i);
        sites.add(m.methodName().stringValue());
      }
    if (sites.size() != methods.size() || !methods.containsAll(sites)) throw new AssertionError(name + " " + sites);
    if (path.equals(BROWSER)) {
      var code =
          cf.parse(out).methods().stream().filter(m -> m.methodName().equalsString("generateContractsForBrowser"))
              .findFirst().orElseThrow().code().orElseThrow();
      var calls = code.elementStream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
          .map(i -> i.owner().asInternalName() + "." + i.name().stringValue() + i.type().stringValue()).toList();
      int pos = calls.indexOf("CampaignRandom.direct(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;");
      if (pos < 0 || !calls.get(pos + 1).equals("java/util/Random.nextLong()J")
          || !calls.get(pos + 2).equals("java/util/Random.<init>(J)V")
          || !calls.contains("java/util/Collections.shuffle(Ljava/util/List;Ljava/util/Random;)V"))
        throw new AssertionError("Private offer source changed");
    }
    return defineClass(null, out, 0, out.length);
  }

  private void run() throws Exception {
    route("AoTDTradeContract", Set.of());
    route("rewards/creators/AoTDContractRewardCreatorManager", Set.of("pickAdditionalRewardsForContract"));
    route("rewards/creators/impl/rewards/GenericSpecialItemCreator", Set.of("addNewRewardToContract"));
    var browser = route(BROWSER, Set.of("generateContractsForBrowser", "applyGeneratedContractRewards"));
    var offers = browser.getMethod("generateContractsForBrowser", int.class, int.class);
    var range = browser.getDeclaredMethod("rollRange", Random.class, int.class, int.class);
    range.setAccessible(true);
    var assign = browser.getDeclaredMethod("applyGeneratedContractRewards", List.class, int.class);
    assign.setAccessible(true);
    var roll =
        browser.getDeclaredMethod("rollAdditionalRewardsCount", AoTDTradeContract.class, int.class, Random.class);
    roll.setAccessible(true);
    var core = route(CORE, Set.of("<init>"));
    var ctor = core.getConstructor();
    var reward = core.getDeclaredField("aiCoresToGive");
    reward.setAccessible(true);
    var original = Class.forName((CONTRACTS + CORE).replace('/', '.'));
    var reference = original.getDeclaredField("aiCoresToGive");
    reference.setAccessible(true);
    var persistent = new HashMap<String, Object>();
    persistent.put(AoTDTradeManager.memkey, new AoTDTradeManager() {
      @Override
      public LinkedHashSet<String> getPossibleCommoditiesDemandedOrSupplied() {
        return new LinkedHashSet<>(List.of("food"));
      }
    });
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getPersistentData" -> persistent;
      case "getFaction" -> null;
      case "getAllFactions" -> List.of();
      default -> throw new AssertionError(m);
    }));
    int checkedAssignments = 0;
    for (long seed : List.of(19L, 123456L)) {
      var control = new Random(963);
      var ambient = new Random(963);
      Misc.random = ambient;
      offers.invoke(null, 2, 1);
      control.nextLong();
      CampaignRandom.start(seed);
      try {
        for (int phase = 0; phase <= 2; phase++) {
          if (phase == 1) CampaignRandom.enterReload();
          if (phase == 2) CampaignRandom.enterSimulation();
          String key = CONTRACTS + BROWSER + ".generateContractsForBrowser(II)Ljava/util/List;/direct";
          if (!((List<?>) offers.invoke(null, 2, 1)).isEmpty() || CampaignRandom.draws(key) != 2)
            throw new AssertionError("Offer seed");
          var explicit = new Random(seed);
          var vanilla = new Random(seed);
          for (int i = 0; i < 48; i++) if ((int) range.invoke(null, explicit, 4, 97) != 4 + vanilla.nextInt(94))
            throw new AssertionError("Explicit RNG changed");
          if (phase != 0) continue;
          var contract = new AoTDTradeContract("test", null, null, 2);
          String rewardKey = CONTRACTS + BROWSER + ".applyGeneratedContractRewards(Ljava/util/List;I)V/direct";
          var referenceRoll = SimulationRandomStream.named(SimulationRandomStream.mix(seed), rewardKey);
          // At level five a roll above .3 ends before the addon registry is consulted.
          if ((int) roll.invoke(null, contract, 5, referenceRoll) == 0) {
            assign.invoke(null, List.of(contract), 5);
            if (CampaignRandom.draws(rewardKey) != 1) throw new AssertionError("Bonus rewards");
            checkedAssignments++;
          }
          var expected =
              SimulationRandomStream.named(SimulationRandomStream.mix(seed), CONTRACTS + CORE + ".<init>()V/direct");
          for (int i = 0; i < 128; i++) {
            Misc.random = expected;
            Object old = original.getConstructor().newInstance();
            Misc.random = ambient;
            if (!reward.get(ctor.newInstance()).equals(reference.get(old))) throw new AssertionError("AI cores");
          }
        }
      } finally {
        CampaignRandom.finish(null);
      }
      offers.invoke(null, 2, 1);
      control.nextLong();
      if (ambient.nextLong() != control.nextLong()) throw new AssertionError("Ambient source");
    }
    if (checkedAssignments == 0) throw new AssertionError("No bonus reward trial");
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getBoolean", "isDevMode" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      default -> throw new AssertionError(m);
    }));
    var original = Misc.random;
    var sector = Global.getSector();
    try {
      new WorldOffersCheck().run();
    } finally {
      Misc.random = original;
      Global.setSector(sector);
    }
    System.out.println("PASS: AoTD offer seed, reward sites, real AI cores and private shuffle");
  }
}
