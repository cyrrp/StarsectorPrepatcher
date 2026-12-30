import com.starsector.prepatcher.headless.compat.CampaignTrade;
import com.starsector.prepatcher.headless.compat.ModCampaignRandom;
import com.starsector.prepatcher.headless.compat.ModCampaignRandomCalls;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import data.kaysaar.aotd.tot.scripts.trade.AoTDSectorExternalIndex;
import data.kaysaar.aotd.tot.scripts.trade.AoTDSectorExternalIndex.Offer;
import data.kaysaar.aotd.tot.scripts.trade.manager.AoTDTradeManager;
import data.kaysaar.aotd.tot.scripts.trade.models.AoTDFactionTradeData.Shipment;
import data.kaysaar.aotd.tot.scripts.trade.models.AoTDMarketData;
import data.kaysaar.aotd.tot.scripts.trade.tasks.AoTDExternalTradeSolver;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.classfile.*;
import java.lang.instrument.*;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** Exercise the real two pickers and settlement, excluding external scavenger and overflow policy. */
public class CampaignTradeCheck {
  public static final class Agent implements ClassFileTransformer {
    static volatile boolean tested;
    static final boolean TRACE = Boolean.getBoolean("traceCallers");
    private static final CampaignTrade trade = TRACE ? new CampaignTradeInputs() : new CampaignTrade();
    private static ModCampaignRandomCalls world;

    public static void premain(String args, Instrumentation inst) {
      inst.addTransformer(trade, true);
      inst.addTransformer(new Agent(), true);
      if (TRACE) CampaignRandom.register(inst);
      else {
        world = new ModCampaignRandomCalls(ModCampaignRandom.class.describeConstable().orElseThrow());
        inst.addTransformer(world, true);
      }
    }

    @Override
    public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] adapted) {
      if (CampaignTradeInputs.MANAGER.equals(name)) {
        if (TRACE && (!ClassFile.of().verify(adapted).isEmpty() || CampaignTradeInputs.apply(loader, adapted) != null))
          throw new AssertionError("Trade manager");
        return null;
      }
      if (!CampaignTrade.TARGET.equals(name)) return null;
      var cf = ClassFile.of();
      if (!cf.verify(adapted).isEmpty() || trade.transform(loader, name, previous, domain, adapted) != null)
        throw new AssertionError("Invalid transformation");
      CampaignTrade.check();
      var result = cf.transformClass(cf.parse(adapted), (b, e) -> {
        if (e instanceof MethodModel m && (m.methodName().equalsString("applyScavengerGuildIfNeeded")
            || m.methodName().equalsString("distributeHarvestOverflow")))
          b.withMethodBody(m.methodName().stringValue(), m.methodTypeSymbol(), m.flags().flagsMask(),
              CodeBuilder::return_);
        else b.with(e);
      });
      tested = true;
      return result;
    }
  }

  private static Offer offer(int n, int amount, float weight, String id) throws Exception {
    var ctor = AoTDMarketData.class.getDeclaredConstructor(String.class);
    ctor.setAccessible(true);
    var data = ctor.newInstance("trade-" + n);
    data.remainingNet.put(id, amount);
    return new Offer(null, data, Math.abs(amount), weight);
  }

  static List<Integer> run(String id, int demand) throws Exception {
    var index = new AoTDSectorExternalIndex();
    var sellers = new ArrayList<Offer>();
    for (int i = 0; i < 12; i++) sellers.add(offer(i, 7 + i, 1 + .125f * i, id));
    index.exportersByCommodity.put(id, sellers);
    index.importersByCommodity.put(id, new ArrayList<>(List.of(offer(22, -demand, .25f, id))));
    new AoTDExternalTradeSolver().runMonthEndExternalTrade(index);
    var sales = sellers.stream().map(s -> s.data.getSoldOutside(id)).toList();
    if (sales.stream().mapToInt(Integer::intValue).sum() != demand || !Agent.tested)
      throw new AssertionError("No matching " + sales);
    return sales;
  }

  private static void exchange(String sellerId) throws Exception {
    var index = new AoTDSectorExternalIndex();
    var data = offer(1, 4, 1f, "case").data;
    data.marketId = sellerId;
    var market = (MarketAPI) Proxy.newProxyInstance(MarketAPI.class.getClassLoader(), new Class<?>[]{MarketAPI.class},
        (p, m, a) -> {
          throw new AssertionError(m);
        });
    var sellers = new ArrayList<Offer>();
    sellers.add(null); // runForCommodity excludes absent entries before adding picker items.
    sellers.add(new Offer(market, data, 4, 1f));
    index.exportersByCommodity.put("case", sellers);
    index.importersByCommodity.put("case", new ArrayList<>(List.of(offer(2, -4, 1f, "case"))));
    new AoTDExternalTradeSolver().runMonthEndExternalTrade(index);
    if (data.getSoldOutside("case") != 4) throw new AssertionError("Missing sale");
  }

  private static String phase(String name, long phaseSeed) throws Exception {
    var ref = SimulationRandomStream.named(SimulationRandomStream.mix(phaseSeed), "AoTD.trade/case");
    exchange("Aa");
    exchange("BB"); // Equal String.hashCode, different market.
    for (int i = 0; i < 4; i++) ref.nextDouble();
    return name + "\tAoTD.trade/case\t8\t" + Long.toHexString(ref.digest());
  }

  private static void phases() throws Exception {
    long seed = 123456;
    var table = Files.createTempFile("exchange", ".tsv");
    var trace = new ByteArrayOutputStream();
    var out = System.out;
    try (var capture = new PrintStream(trace)) {
      System.setOut(capture);
      exchange("before");
      CampaignRandom.start(seed);
      var manager = new AoTDTradeManager();
      var group = manager.getFactionTradeData("test");
      var seller = offer(1, 5, 1f, "ore").data;
      var buyer = offer(2, -3, 1f, "ore").data;
      seller.netProductionValues.put("ore", 5);
      buyer.netProductionValues.put("ore", -3);
      group.putMarketSnapshot(seller);
      group.putMarketSnapshot(buyer);
      manager.commitPreparedSnapshots(List.of());
      String generation = phase("generation", seed);
      CampaignRandom.enterReload();
      String reload = phase("reload", seed ^ 0x72656c6f6164L);
      CampaignRandom.enterSimulation();
      if (!manager.commitPreparedSnapshots(List.of()) || manager.settleInternalTrade(1, List.of())
          || !manager.settleInternalTrade(0, List.of(new Shipment(seller, buyer, "ore", 3)))
          || seller.getRemainingNet("ore") != 2 || buyer.getRemainingNet("ore") != 0)
        throw new AssertionError("Internal trade");
      CampaignTrade.check();
      String simulation = phase("simulation", ~seed);
      CampaignRandom.enterEncounter();
      exchange("encounter");
      CampaignRandom.leaveEncounter();
      CampaignRandom.shuffle(List.of(), "unused");
      CampaignRandom.checkpoint(1);
      CampaignRandom.checkpoint(4);
      CampaignRandom.finish(table);
      var rows = Files.readAllLines(table);
      if (!rows.equals(List.of("phase\tmethod\tcalls\tdigest", generation, reload, simulation)))
        throw new AssertionError(rows);
      if (Boolean.getBoolean("traceCallers")) {
        var offers = trace.toString().lines().filter(s -> s.startsWith("[Trade]")).toList();
        var books = trace.toString().lines().filter(s -> s.startsWith("[TradeBook]")).toList();
        var rowsSeen = trace.toString().lines().filter(s -> s.startsWith("[TradeMarket]")).toList();
        if (!books
            .equals(List.of("[TradeBook] phase=simulation stage=before", "[TradeBook] phase=simulation stage=settled"))
            || rowsSeen.size() != 4 || !rowsSeen.get(2).endsWith(" net=ore:5, left=ore:2,")
            || !trace.toString().contains("[TradeOffers] id=case supply=Aa:4:3f800000,"))
          throw new AssertionError(trace);
        var rolls = trace.toString().lines().filter(s -> s.startsWith("[WorldRoll]")).toList();
        if (!offers.stream().map(s -> s.split(" ")[2]).toList()
            .equals(List.of("phase=generation", "phase=generation", "phase=reload", "phase=reload", "phase=simulation",
                "phase=simulation"))
            || offers.stream().distinct().count() != 6
            || !rolls.equals(
                List.of("[WorldRoll] tick=1 calls=8 digest=" + simulation.split("\t")[3] + " site=AoTD.trade/case")))
          throw new AssertionError(trace);
      } else if (trace.toString().contains("[Trade")) throw new AssertionError("Trace not disabled");
    } finally {
      System.setOut(out);
      Files.delete(table);
    }
  }

  private static void checkManagerShape() throws Exception {
    var cf = ClassFile.of();
    var loader = CampaignTradeCheck.class.getClassLoader();
    try (var in = loader.getResourceAsStream(CampaignTradeInputs.MANAGER + ".class")) {
      var input = in.readAllBytes();
      var routed = CampaignTradeInputs.apply(loader, input);
      if (routed == null || !cf.verify(routed).isEmpty() || CampaignTradeInputs.apply(loader, routed) != null)
        throw new AssertionError("CampaignTradeInputs bytecode");
      var partial = cf.transformClass(cf.parse(routed), ClassTransform
          .dropping(e -> e instanceof MethodModel m && m.methodName().equalsString("settleInternalTrade")));
      try {
        CampaignTradeInputs.apply(loader, partial);
        throw new AssertionError("Lost settlement observer");
      } catch (IllegalStateException expected) {
        if (!expected.getMessage().contains("Incomplete AoTD")) throw expected;
      }
    }
  }

  private static void nested() {
    var picker = new WeightedRandomPicker<String>();
    var other = new WeightedRandomPicker<String>();
    picker.add("outer");
    other.add("inner");
    var hidden = SimulationRandomStream.named(111, "hidden");
    var inner = SimulationRandomStream.named(111, "inner");
    picker.setRandom(new Random(5) {
      @Override
      public float nextFloat() {
        CampaignRandom.trade(other, inner);
        other.pick();
        return .5f;
      }
    });
    CampaignRandom.trade(picker, hidden);
    if (hidden.calls() != 0 || inner.calls() != 2) throw new AssertionError("Nested non-trade pick captured");
    picker.setRandom(null);
    var error = new IllegalArgumentException();
    try {
      CampaignRandom.trade(picker, new Random() {
        @Override
        public double nextDouble() {
          CampaignRandom.trade(other, inner);
          throw error;
        }
      });
      throw new AssertionError("Exception swallowed");
    } catch (IllegalArgumentException ex) {
      if (ex != error) throw ex;
    }
    other.pick();
    if (inner.calls() != 4) throw new AssertionError("Nested trade source leaked");
  }

  private static List<Integer> session(int prior) throws Exception {
    CampaignRandom.start(123456);
    try {
      CampaignRandom.enterSimulation();
      if (prior > 0) run("ore", prior);
      var results = run("food", 28);
      var picker = new WeightedRandomPicker<String>();
      picker.add("low", .125f);
      picker.add("high", .25f);
      Random direct = new Random(582);
      picker.setRandom(direct);
      var explicit = new Random(582);
      var hidden = new Random(123);
      var response = CampaignRandom.trade(picker, hidden);
      if (!response.equals(explicit.nextFloat() * .375f <= .125f ? "low" : "high")
          || direct.nextLong() != explicit.nextLong() || hidden.nextLong() != new Random(123).nextLong())
        throw new AssertionError("Explicit picker changed");
      picker.setRandom(null);
      // Rounding before multiplication lands exactly on .125f and would select low.
      if (!"high".equals(CampaignRandom.trade(picker, new Random() {
        @Override
        public double nextDouble() {
          return 1d / 3 + 2e-8;
        }
        @Override
        public float nextFloat() {
          throw new AssertionError("Wrong draw");
        }
      }))) throw new AssertionError("Premature rounding");
      var source = new Random(234);
      var check = new Random(234);
      for (int i = 0; i < 5000; i++) {
        Object result = CampaignRandom.trade(picker, source);
        if (!result.equals((float) (check.nextDouble() * .375f) <= .125f ? "low" : "high"))
          throw new AssertionError("Wrong selection at " + i);
      }
      if (source.nextLong() != check.nextLong()) throw new AssertionError("Incorrect consumption");
      nested();
      return results;
    } finally {
      CampaignRandom.finish(null);
    }
  }

  public static void main(String[] args) throws Exception {
    checkManagerShape();
    phases();
    var expected = session(0);
    if (!expected.equals(session(10)) || !expected.equals(session(125)))
      throw new AssertionError("Cross-commodity interference");
    if (!Agent.TRACE) {
      ModCampaignRandom.start(123456);
      try {
        ModCampaignRandom.enterSimulation();
        if (!expected.equals(run("food", 28)) || ModCampaignRandom.draws("AoTD.trade/food") == 0)
          throw new AssertionError("Standalone trade diverged");
        Agent.world.check();
        CampaignTrade.check();
      } finally {
        ModCampaignRandom.finish();
      }
    }
    System.out.println("PASS AoTD trade preserves sales after unrelated matches " + expected);
  }
}
