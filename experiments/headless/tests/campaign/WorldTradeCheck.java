import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager.RouteData;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;

/** AoTD's real cargo cap and spawnFleet prologue, stopping at the fleet factory. */
public final class WorldTradeCheck extends ClassLoader {
  private static final String OWNER = "data/kaysaar/aotd/tot/scripts/trade/route/AoTDEconomyRouteManager";
  private static final String ROUTE = "Lcom/fs/starfarer/api/impl/campaign/fleets/RouteManager$RouteData;";

  private Class<?> fixture(boolean routed) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(OWNER + ".class")) {
      source = file.readAllBytes();
    }
    var cf = ClassFile.of(ClassFile.DebugElementsOption.DROP_DEBUG, ClassFile.LineNumbersOption.DROP_LINE_NUMBERS);
    if (routed) {
      source = CampaignRandomCalls.apply(this, OWNER, source);
      if (source == null || !cf.verify(source).isEmpty() || CampaignRandomCalls.apply(this, OWNER, source) != null)
        throw new AssertionError(OWNER);
    }
    var model = cf.parse(source);
    var sites = new java.util.HashMap<String, Integer>();
    for (var m : model.methods()) if (m.code().isPresent()) {
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")
            && !i.name().equalsString("active"))
          sites.merge(m.methodName() + "/" + i.name(), 1, Integer::sum);
    }
    if (routed && !sites.equals(Map.of("addRouteFleetIfPossible/draw", 3, "createData/draw", 1,
        "setDelayAndSendMessage/draw", 1, "spawnFleet/nextSeed", 1, "capGeneratedCargoAmount/direct", 1)))
      throw new AssertionError(sites);
    var bytes = cf.build(ClassDesc.of("TradeScope" + routed), c -> {
      int flags = ClassFile.ACC_STATIC | ClassFile.ACC_PUBLIC;
      for (var m : model.methods()) {
        if (m.methodName().equalsString("capGeneratedCargoAmount")) c.withMethod("cap", m.methodTypeSymbol(), flags,
            b -> b.transformCode(m.code().orElseThrow(), CodeTransform.ACCEPT_ALL));
        if (m.methodName().equalsString("spawnFleet"))
          c.withMethod("source", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;" + ROUTE + ")Ljava/util/Random;"),
              flags, b -> b.transformCode(m.code().orElseThrow(), new CodeTransform() {
                boolean done;
                @Override
                public void accept(CodeBuilder out, CodeElement e) {
                  if (done) return;
                  if (e instanceof InvokeInstruction i && i.name().equalsString("createTradeRouteFleet")) {
                    out.swap().pop().areturn();
                    done = true;
                  } else out.with(e);
                }
              }));
      }
    });
    return defineClass(null, bytes, 0, bytes.length);
  }

  public static void main(String[] args) throws Exception {
    Global.setSettings((SettingsAPI) Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (p, m, a) -> switch (m.getName()) {
          case "getBoolean", "isDevMode" -> false;
          case "getColor" -> java.awt.Color.WHITE;
          case "getFloat" -> 1f;
          case "getInt" -> 1;
          default -> throw new AssertionError(m);
        }));
    var test = new WorldTradeCheck();
    var before = test.fixture(false);
    var after = test.fixture(true);
    var cargo = after.getMethod("cap", int.class);
    var seed = after.getMethod("source", Object.class, RouteData.class);
    var explicit = new RouteData("case", null, -873L, null);
    var empty = new RouteData("case", null, null, null);
    for (var owner : java.util.List.of(before, after)) {
      var original = owner.getMethod("cap", int.class);
      Misc.random.setSeed(624);
      var check = new Random(624);
      for (int i = 0; i < 128; i++) {
        if ((int) original.invoke(null, 2200) != 1000 + check.nextInt(1001)) throw new AssertionError();
      }
    }
    for (int scenario : new int[]{624, 11}) {
      var phase = SimulationRandomStream.mix(~(long) scenario);
      var amounts = SimulationRandomStream.named(phase, OWNER + ".capGeneratedCargoAmount(I)I/direct");
      var seeds = SimulationRandomStream.named(phase,
          OWNER + ".spawnFleet(" + ROUTE + ")Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;/new");
      CampaignRandom.start(scenario);
      try {
        CampaignRandom.enterSimulation();
        Misc.random.setSeed(50);
        for (int i = 0; i < 512; i++) {
          int amount = 1490 + i % 99;
          int expected = amount <= 1500 ? amount : Math.min(amount, 1000 + amounts.nextInt(1001));
          if ((int) cargo.invoke(null, amount) != expected) throw new AssertionError("cargo");
          if (((Random) seed.invoke(null, null, explicit)).nextLong() != new Random(-873L).nextLong()
              || ((Random) seed.invoke(null, null, empty)).nextLong() != new Random(seeds.nextLong()).nextLong())
            throw new AssertionError("route seed");
        }
        CampaignRandom.enterEncounter();
        if ((int) cargo.invoke(null, 2300) != 1000 + new Random(50).nextInt(1001))
          throw new AssertionError("unscoped cargo");
        CampaignRandom.leaveEncounter();
      } finally {
        CampaignRandom.finish(Path.of("trade-" + scenario + ".tsv"));
      }
    }
    System.out.println("PASS AoTD route cargo, supplied and absent seeds, inactive and encounter fallback");
  }
}
