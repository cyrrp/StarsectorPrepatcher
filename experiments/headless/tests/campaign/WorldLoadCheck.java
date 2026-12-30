import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.constant.MethodTypeDesc;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.ArrayList;
import java.util.List;

/** Match only the implicit generators in real onGameLoad paths, including Kotlin default dispatch. */
public final class WorldLoadCheck {
  private static void check(String name, String... sites) throws Exception {
    var loader = WorldLoadCheck.class.getClassLoader();
    byte[] source;
    try (var in = loader.getResourceAsStream(name + ".class")) {
      source = in.readAllBytes();
    }
    var cf = ClassFile.of();
    var out = CampaignRandomCalls.apply(loader, name, source);
    if (out == null || !cf.verify(out).isEmpty() || CampaignRandomCalls.apply(loader, name, out) != null)
      throw new AssertionError(name);
    var left = new ArrayList<>(List.of(sites));
    for (var m : cf.parse(out).methods())
      if (m.code().isPresent()) for (var op : m.code().get()) if (op instanceof InvokeInstruction i
          && i.owner().asInternalName().equals("CampaignRandom") && !i.name().equalsString("active")) {
            var key = m.methodName().stringValue() + "/" + i.name().stringValue();
            if (!left.remove(key)) throw new AssertionError(name + " unexpected " + key);
          }
    if (!left.isEmpty()) throw new AssertionError(name + " missing " + left);
  }

  private static void defenseFleet(String name) throws Exception {
    var loader = WorldLoadCheck.class.getClassLoader();
    var cf = ClassFile.of();
    byte[] source;
    try (var in = loader.getResourceAsStream(name + ".class")) {
      source = in.readAllBytes();
    }
    var explicit = cf.transformClass(cf.parse(source),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("spawnDefenseFleet"), (b, op) -> {
          if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/util/Random")
              && i.name().equalsString("<init>") && i.type().equalsString("()V"))
            b.ldc(91L).invokespecial(i.owner().asSymbol(), "<init>", MethodTypeDesc.ofDescriptor("(J)V"));
          else b.with(op);
        }));
    for (byte[] bytes : List.of(source, explicit)) {
      var out = CampaignRandomCalls.apply(loader, name, bytes);
      if (out == null || !cf.verify(out).isEmpty()) throw new AssertionError(name);
      var fleet = cf.parse(out).methods().stream().filter(m -> m.methodName().equalsString("spawnDefenseFleet"))
          .findFirst().orElseThrow().code().orElseThrow();
      long count = fleet.elementStream().filter(op -> op instanceof InvokeInstruction i
          && i.owner().asInternalName().equals("CampaignRandom") && i.name().equalsString("nextSeed")).count();
      if (count != (bytes == source ? 1 : 0)) throw new AssertionError(name + " seeds=" + count);
    }
  }

  public static void main(String[] args) throws Exception {
    check("originem/al/scripts/world/systems/Agustin", "generate/direct", "adjustRelationships/direct");
    check("landlordsector/LandlordsectorModPlugin", "onGameLoad/nextSeed");
    check("landlordsector/MonthlyTick", "<init>/nextSeed");
    check("landlordsector/MarketRules", "listings/nextSeed", "listings/nextSeed");
    check("roiderUnion/world/SectorGenHelper", "genVoidResource/direct", "hasOrganics/direct", "hasRareOre/direct",
        "hasVolatiles/direct");
    check("assortment_of_things/relics/RelicsGenerator", "generateStations/nextSeed",
        "generateStations/collectionSource", "generateConditions/nextSeed", "generateConditions/nextSeed",
        "generateConditions/collectionSource", "generateConditions/collectionSource",
        "generateCondition/collectionSource");
    check("assortment_of_things/exotech/ExotechGenerator", "generateExoship/nextSeed",
        "generateExoship/collectionSource", "generateHideout/collectionSource", "generateHideout/collectionSource",
        "generateBeacons/collectionSource");
    check("assortment_of_things/relics/RelicStations$stations$9$2", "invoke/nextSeed");
    check("assortment_of_things/relics/RelicStations$stations$10$2", "invoke/nextSeed", "invoke/nextSeed",
        "invoke/nextSeed");
    String path = "assortment_of_things/abyss/procgen/";
    check(path + "AbyssFleetEquipUtils", "addAICores/nextSeed", "addHullmods/collectionSource");
    check(path + "biomes/AbyssalWastes", "populateEntities/nextSeed", "spawnDefenseFleet/nextSeed",
        "createThreatFleet/direct");
    for (String sea : List.of("Harmony", "Serenity", "Solitude", "Tranquility"))
      defenseFleet(path + "biomes/SeaOf" + sea);
    System.out.println("PASS: Landlord, Roider and RAT generation routes");
  }
}
