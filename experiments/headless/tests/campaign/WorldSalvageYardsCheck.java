import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.BaseIndustry;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.StaxDriver;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.util.Random;

/** The three IndEvo salvage yards roll NPC production on initial apply and every month. */
public final class WorldSalvageYardsCheck {
  private static final String NAME = "indevo.industries.salvageyards.industry.SalvageYards";
  private static final String SITE = NAME.replace('.', '/') + ".<init>()V/new";

  private static int expected(Random source, int size) {
    int change = source.nextInt(2);
    return Math.max(1, size + 1 + (source.nextBoolean() ? -change : change));
  }

  private static XStream serializer(Class<?> type) {
    // Match the RC10 Random aliases. Round-trip only our freshly created industry.
    var xml = new XStream(new StaxDriver());
    xml.setClassLoader(type.getClassLoader());
    XStream.setupDefaultSecurity(xml);
    xml.allowTypes(new Class<?>[]{type, Random.class, com.fs.starfarer.api.combat.MutableStat.class});
    xml.setMode(XStream.ID_REFERENCES);
    xml.alias("Random", Random.class);
    xml.aliasAttribute(Random.class, "seed", "s");
    xml.aliasAttribute(Random.class, "nextNextGaussian", "n");
    xml.aliasAttribute(Random.class, "haveNextNextGaussian", "h");
    return xml;
  }

  private static void explicitSeed(WorldCheck loader) throws Exception {
    var cf = ClassFile.of();
    String owner = NAME.replace('.', '/');
    try (var in = loader.getResourceAsStream(owner + ".class")) {
      var explicit = cf.transformClass(cf.parse(in.readAllBytes()),
          ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("<init>"), (b, op) -> {
            if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/util/Random"))
              b.ldc(33L).invokespecial(i.owner().asSymbol(), "<init>", MethodTypeDesc.ofDescriptor("(J)V"));
            else b.with(op);
          }));
      if (!cf.verify(explicit).isEmpty() || CampaignRandomCalls.apply(loader, owner, explicit) != null)
        throw new AssertionError("explicit yard seed");
    }
  }

  public static void main(String[] args) throws Exception {
    var loader = new WorldCheck();
    explicitSeed(loader);
    var type = loader.route(NAME);
    var ctor = type.getConstructor();
    var roll = type.getDeclaredMethod("getNewMonthlyOutput");
    roll.setAccessible(true);
    var field = type.getDeclaredField("random");
    field.setAccessible(true);
    if (field.get(ctor.newInstance()).getClass() != Random.class) throw new AssertionError();
    var xml = serializer(type);
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, m, a) -> {
      if (m.getName().equals("getIndustrySpec")) return null;
      throw new AssertionError(m);
    }));
    long seed = 123456L;
    var stream = SimulationRandomStream.named(SimulationRandomStream.mix(seed), SITE);
    CampaignRandom.start(seed);
    try {
      var yard = (BaseIndustry) ctor.newInstance();
      Random oracle = new Random(stream.nextLong());
      MarketAPI market = WorldCheck.stub(MarketAPI.class, (p, m, a) -> {
        if (m.getName().equals("getSize")) return 5;
        throw new AssertionError(m);
      });
      yard.setMarket(market);
      if ((int) roll.invoke(yard) != expected(oracle, 5) || CampaignRandom.draws(SITE) != 2)
        throw new AssertionError("initial output");
      yard.setMarket(null);
      var saved = xml.toXML(yard);
      CampaignRandom.enterReload();
      var restored = (BaseIndustry) xml.fromXML(saved);
      if (CampaignRandom.draws(SITE) != 0 || restored == yard || field.get(restored) == field.get(yard))
        throw new AssertionError("Reconstructed RNG from the reload stream");
      yard.setMarket(market);
      restored.setMarket(market);
      CampaignRandom.enterSimulation();
      for (int month = 1; month <= 64; month++) {
        int value = expected(oracle, 5);
        if ((int) roll.invoke(yard) != value || (int) roll.invoke(restored) != value)
          throw new AssertionError("month " + month);
      }
      if (CampaignRandom.draws(SITE) != 0) throw new AssertionError("rerolled seed");
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println("PASS: persistent IndEvo salvage yard RNG, XStream reload and 64 monthly rolls");
  }
}
