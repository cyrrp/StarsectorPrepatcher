import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import indevo.industries.artillery.utils.ArtilleryStationPlacer.VisionType;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.util.*;

public final class WorldIndustryCheck extends ClassLoader {
  private static final String STATIONS = "indevo/exploration/stations/DerelictStationPlacer";
  private static final String ART = "indevo/industries/artillery/utils/ArtilleryStationPlacer";
  private static final String VISION = "placeVision(Lcom/fs/starfarer/api/campaign/StarSystemAPI;Ljava/lang/String;)V";
  private static final String SETTING = "indevo/config/Setting";
  private static VisionType picked;
  private static long remaining;

  private ClassModel route(String name, List<String> expected) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var result = CampaignRandomCalls.apply(this, name, source);
    if (expected.isEmpty()) {
      if (result != null) throw new AssertionError(name);
      return null;
    }
    var cf = ClassFile.of();
    if (!cf.verify(result).isEmpty() || CampaignRandomCalls.apply(this, name, result) != null)
      throw new AssertionError(name);
    var actual = new ArrayList<String>();
    var model = cf.parse(result);
    for (var m : model.methods()) if (m.code().isPresent()) {
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
          if (i.name().equalsString(name.equals(STATIONS) ? "shuffle" : "nextSeed"))
            actual.add(m.methodName().stringValue() + m.methodType().stringValue());
          else if (!i.name().equalsString("active")) throw new AssertionError(i);
        }
    }
    if (!actual.equals(expected)) throw new AssertionError(actual);
    return model;
  }

  public static void capture(StarSystemAPI system, String faction, VisionType selection, Random source) {
    picked = selection;
    remaining = source.nextLong();
  }

  private void stations() throws Exception {
    var model = route(STATIONS, List.of("init()V"));
    var out = ClassFile.of().transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("init"), (b, op) -> {
          if (op instanceof FieldInstruction f && f.owner().asInternalName().equals(SETTING)) b.aconst_null();
          else if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals(SETTING)) {
            if (i.name().equalsString("value")) b.pop().fconst_1();
            else if (i.name().equalsString("enabled")) b.pop().iconst_1();
            else throw new AssertionError(i);
          } else b.with(op);
        }));
    var type = defineClass(null, out, 0, out.length);
    var instance = type.getConstructor().newInstance();
    var field = type.getDeclaredField("random");
    field.setAccessible(true);
    var systems = new ArrayList<StarSystemAPI>();
    for (int j = 0; j < 495; j++) systems.add(WorldCheck.stub(StarSystemAPI.class, (p, method, args) -> {
      throw new AssertionError(method);
    }));
    var order = new ArrayList<>();
    // Every system is inhabited. The real loop must visit all of them and reject
    // each before attempting placement with StarSystemGenerator.random.
    var economy = WorldCheck.stub(EconomyAPI.class, (p, method, args) -> {
      if (!method.getName().equals("getMarkets")) throw new AssertionError(method);
      order.add(args[0]);
      return List.of("occupied");
    });
    var old = Global.getSector();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getStarSystems" -> Collections.unmodifiableList(systems);
      case "getEconomy" -> economy;
      case "getEntitiesWithTag" -> List.of();
      default -> throw new AssertionError(method);
    }));
    try {
      for (long seed : List.of(17L, 19L)) {
        var expected = new ArrayList<>(systems);
        Collections.shuffle(expected,
            SimulationRandomStream.named(SimulationRandomStream.mix(seed), STATIONS + ".init()V/shuffle"));
        order.clear();
        StarSystemGenerator.random.setSeed(42);
        CampaignRandom.start(seed);
        try {
          type.getMethod("init").invoke(instance);
        } finally {
          CampaignRandom.finish(null);
        }
        if (field.get(instance) != StarSystemGenerator.random
            || StarSystemGenerator.random.nextLong() != new Random(42).nextLong() || order.size() != expected.size())
          throw new AssertionError(seed);
        for (int j = 0; j < expected.size(); j++) if (expected.get(j) != order.get(j)) throw new AssertionError(j);
      }
    } finally {
      Global.setSector(old);
    }
  }

  static void check() throws Exception {
    var loader = new WorldIndustryCheck();
    loader.stations();
    loader.route("indevo/industries/ruinfra/utils/DerelictInfrastructurePlacer", List.of());
    loader.route("indevo/industries/derelicts/utils/RuinsManager", Collections.nCopies(2, "placeIndustrialRuins()V"));
    var model = loader.route(ART, List.of("placeDerelictArtilleries()V", VISION));
    // One system with no existing vision, equal weights for all three station types.
    // Leave the actual picker and the hand-off of the same RNG to placement intact.
    var out = ClassFile.of().transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("pickVisionType")
            || VISION.equals(m.methodName().stringValue() + m.methodType().stringValue()), (b, op) -> {
              if (op instanceof FieldInstruction f && f.owner().asInternalName().equals(SETTING)) b.aconst_null();
              else if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals(SETTING)
                  && i.name().equalsString("value"))
                b.pop().fconst_1();
              else if (op instanceof InvokeInstruction i && i.name().equalsString("hasVision")) b.pop().iconst_0();
              else if (op instanceof InvokeInstruction i && i.name().equalsString("placeVision"))
                b.invokestatic(ClassDesc.of("WorldIndustryCheck"), "capture", i.typeSymbol());
              else b.with(op);
            }));
    var method =
        loader.defineClass(null, out, 0, out.length).getMethod("placeVision", StarSystemAPI.class, String.class);
    var choices = List.of(VisionType.LIGHTHOUSE, VisionType.DRONES, VisionType.SEARCHLIGHT);
    var source = SimulationRandomStream.named(SimulationRandomStream.mix(123456L), ART + "." + VISION + "/new");
    CampaignRandom.start(123456L);
    try {
      for (int i = 0; i < 128; i++) {
        boolean derelict = i % 4 != 0;
        var expected = new Random(source.nextLong());
        method.invoke(null, null, derelict ? "IndEvo_derelict" : "player");
        var choice = derelict ? choices.get((int) (expected.nextFloat() * 3f)) : VisionType.WATCHTOWER;
        if (picked != choice || remaining != expected.nextLong()) throw new AssertionError(i);
      }
    } finally {
      CampaignRandom.finish(null);
    }
    System.out.println(
        "PASS: Industrial Evolution system order, seeded placement, station types, downstream draws and explicit ruin seeds");
  }
}
