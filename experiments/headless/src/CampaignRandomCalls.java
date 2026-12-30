import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.Utf8Entry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.Map;
import java.util.Set;
import static java.util.Map.entry;

/** Route only implicit random choices in campaign and world-generation code.
 * The launcher's PRNGs, explicit Random(long), passed Random objects and JDK classes are untouched. */
final class CampaignRandomCalls implements ClassFileTransformer {
  private static final String MISC = "com/fs/starfarer/api/util/Misc";
  private static final String LAZY = "org/lazywizard/lazylib/MathUtils";
  private static final String ARK = "data/scripts/al_ArkgneisisModPlugin";
  private static final String ABYSS = "org/selkie/zea/world/PrepareAbyss";
  private static final String WEAVER = "org/selkie/zea/helpers/ZeaUtils";
  private static final String CAPTAINS = "org/selkie/zea/fleets/ZeaFleetManager";
  private static final String CLOUD =
      "data/scripts/campaign/econ/conditions/terrain/hyperspace/niko_MPC_hyperspaceLinked";
  private static final String MPC = "data/scripts/campaign/niko_MPC_specialProcGenHandler";
  private static final String DEPTHS = "assortment_of_things/abyss/procgen/";
  private static final String BIOMES = DEPTHS + "AbyssBiomeManager";
  private static final String EXOTECH = "assortment_of_things/exotech/ExotechGenerator";
  private static final String RAT_EXTENSIONS = "assortment_of_things/misc/RATExtensionsKt";
  private static final String STATION = "assortment_of_things/relics/RelicStations$stations$";
  private static final String RELICS = "assortment_of_things/relics/RelicsGenerator";
  private static final String WASTES = DEPTHS + "biomes/AbyssalWastes";
  private static final String RO_RESOURCES = "roiderUnion/world/SectorGenHelper";
  private static final String NEBULA = "data/scripts/world/nightcross/NAGen";
  private static final String INTERVAL = "com/fs/starfarer/api/util/IntervalUtil";
  private static final String PICKER = "com/fs/starfarer/api/util/WeightedRandomPicker";
  private static final String RO_HELPER = "roiderUnion/helpers/Helper";
  private static final String RO_NOMADS = "roiderUnion/nomads/NomadsHelper";
  private static final String RO_NAMES = "roiderUnion/nomads/NomadsNameKeeper";
  private static final String INDUSTRY = "indevo/utils/ModPlugin";
  private static final String STATIONS = "indevo/exploration/stations/DerelictStationPlacer";
  private static final String SALVAGE = "indevo/exploration/salvage/utils/IndEvo_SalvageSpecialAssigner";
  private static final String ARTILLERY = "indevo/industries/artillery/utils/ArtilleryStationPlacer";
  private static final String FOG = "indevo/exploration/fog/FogWeatherManager";
  private static final String YARDS = "indevo/industries/salvageyards/industry/SalvageYards";
  private static final String PETS = "indevo/industries/petshop/PetLongevity";
  private static final String VAULTS = "data/kaysaar/aotd/vok/plugins/AoTDDataInserter";
  private static final Set<String> MAGIC_CAPTAINS =
      Set.of("org/magiclib/campaign/MagicCaptainBuilder", "data/scripts/util/MagicCampaign");
  private static final String FREEHOLD = "TM_EF/modname/FreeholdBaseSpawner";
  private static final String STARPOCALYPSE = "starpocalypse/helper/CargoUtils";
  private static final String EXECUTIVES = "second_in_command/scripts/ExecutiveOfficerSalvageSpecialGenerator";
  private static final String APPRO_MATH = "originem/utils/al/MyMath";
  private static final String APPRO = "originem/al/ApproLightModPlugin";
  private static final String APPRO_PLUS = "data/scripts/ApproLightPlusModPlugin";
  private static final String CRATES = "kaysaar/uaf/campaign/crates/UAFCratesManager";
  private static final String THEME = "com/fs/starfarer/api/impl/campaign/procgen/themes/BaseThemeGenerator";
  private static final String OFFICERS = "com/fs/starfarer/api/impl/campaign/events/OfficerManagerEvent";
  private static final String PERSON = "Lcom/fs/starfarer/api/characters/PersonAPI;";
  private static final String SYSTEM = "Lcom/fs/starfarer/api/campaign/StarSystemAPI;";
  private static final String AVALI = "data/scripts/world/AvaliModMarketGen";
  private static final String LORDS = "starlords/controllers/LordController";
  private static final String LORD_UTILS = "starlords/util/Utils";
  private static final String BULTACH = "com/fs/starfarer/api/impl/campaign/bt_DerelictSpawner";
  private static final String SPECIAL_CACHES = "unthemedweapons/procgen/GenSpecialCaches";
  private static final String FORTIFIED_CACHES = "unthemedweapons/procgen/GenFortifiedCaches";
  private static final String CACHE_MATH = "unthemedweapons/util/MathUtils";
  private static final String TRADE = "data/kaysaar/aotd/tot/scripts/trade/route/";
  private static final String CONTRACTS = "data/kaysaar/aotd/tot/scripts/trade/contracts/";
  private static final String CONTRACT = "L" + CONTRACTS + "AoTDTradeContract;";
  private static final String REWARDS = CONTRACTS + "rewards/";
  private static final String MARKET = "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;";
  private static final String ROUTE = "Lcom/fs/starfarer/api/impl/campaign/fleets/RouteManager$RouteData;";
  private static final String FLEET = "Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;";
  private static final String TOKEN = "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
  private static final String SECTOR = "(Lcom/fs/starfarer/api/campaign/SectorAPI;)V";
  private static final String GENERATE = "generate" + SECTOR;
  private static final String CONDITION =
      "randomCondition()Lcom/fs/starfarer/api/impl/campaign/rulecmd/salvage/special/"
          + "ShipRecoverySpecial$ShipCondition;";
  private static final Map<String, Set<String>> GENERATORS = Map.ofEntries(entry(EXECUTIVES, Set.of("generate()V")),
      // MagicLib recomputes numAsteroids after super.init. The clock/id seed
      // used later when placing the actual asteroids is explicit.
      entry("org/magiclib/terrain/MagicAsteroidFieldTerrainPlugin",
          Set.of("init(Ljava/lang/String;" + TOKEN + "Ljava/lang/Object;)V")),
      // Bultach passes LazyLib's default generator directly to shuffle.
      // Jaydee uses the single-argument shuffle only for choosing the hidden wreck.
      entry(BULTACH, Set.of("spawnDerelicts()V")),
      entry("Jaydee8652/JaydeePiracy/campaign/world/jdp_MiscEventGenerator", Set.of("addMadokaBuffalo()V")),
      // FoxTwo shares one local Random between system selection and ship condition.
      // Both the distance from the chosen planet and the angle use Math.random.
      entry("data/hullmods/gcsModPlugin",
          Set.of(
              "addDerelictNearPlanet(Ljava/lang/String;Ldata/enums/PlanetType;Ldata/enums/PlanetType;"
                  + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)" + TOKEN,
              "generateLocationNearPlanet(Lcom/fs/starfarer/api/campaign/PlanetAPI;)Lorg/lwjgl/util/vector/Vector2f;")),
      // The cache generators use the ambient source for placement and wrecks.
      // Preserve caller-supplied loot/picker sources and later cache regeneration.
      entry(SPECIAL_CACHES,
          Set.of("getRandomSystem(Ljava/util/List;)" + SYSTEM, "addEnergyCache(" + SYSTEM + ")V",
              "addMissileCache(" + SYSTEM + ")V", "addBallisticCache(" + SYSTEM + ")V")),
      entry(FORTIFIED_CACHES,
          Set.of("initialize(I)V", "addCache(" + SYSTEM + "Lcom/fs/starfarer/api/util/WeightedRandomPicker;)V")),
      entry(CACHE_MATH,
          Set.of("randBetween(FF)F",
              "randomPointInRing(Lorg/lwjgl/util/vector/Vector2f;FF)Lorg/lwjgl/util/vector/Vector2f;")),
      entry("landlordsector/LandlordsectorModPlugin", Set.of("onGameLoad(Z)V")),
      // The transient listener draws NPC purchases from its own generator.
      // Listings use fresh generators for either rolling a market or growing it.
      entry("landlordsector/MonthlyTick", Set.of("<init>()V")),
      entry("landlordsector/MarketRules",
          Set.of("listings(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;)" + "Llandlordsector/MarketListings;")),
      entry(EXOTECH, Set.of("generateExoship()V", "generateHideout()V", "generateBeacons()V")),
      // generateBeacons picks a system in this helper before choosing its planet locally.
      entry(RAT_EXTENSIONS, Set.of("randomAndRemove(Ljava/util/Collection;)Ljava/lang/Object;")),
      // The Kotlin station callbacks choose the defender fleet and its officers.
      entry(STATION + "9$2", Set.of("invoke(" + TOKEN + ")V")),
      entry(STATION + "10$2", Set.of("invoke(" + TOKEN + ")V")),
      entry(RELICS,
          Set.of("generateStations()V", "generateConditions()V",
              "generateCondition(Lcom/fs/starfarer/api/campaign/PlanetAPI;"
                  + "Lcom/fs/starfarer/api/impl/campaign/procgen/PlanetGenDataSpec;)Ljava/lang/String;")),
      entry(DEPTHS + "AbyssFleetEquipUtils",
          Set.of("addAICores(" + FLEET + "F)V",
              "addHullmods(Lcom/fs/starfarer/api/combat/ShipVariantAPI;"
                  + "Lcom/fs/starfarer/api/characters/MutableCharacterStatsAPI;)V")),
      entry(RO_RESOURCES,
          Set.of("hasOrganics(" + SYSTEM + ")Z", "hasRareOre(" + SYSTEM + ")Z", "hasVolatiles(" + SYSTEM + ")Z",
              "genVoidResource(" + SYSTEM + "Ljava/lang/String;Ljava/util/Map;Lkotlin/jvm/functions/Function1;)V")),
      entry(APPRO, Set.of("generateMaster()V")), entry(APPRO_PLUS, Set.of("generateMaster()V")),
      entry(LORDS, Set.of("createAllLords()V")),
      entry("starlords/util/LordFleetFactory", Set.of("populateCaptains(Lstarlords/person/Lord;)V")),
      entry(CONTRACTS + "AoTDTradeContractBrowserCreator",
          Set.of("generateContractsForBrowser(II)Ljava/util/List;",
              "applyGeneratedContractRewards(Ljava/util/List;I)V")),
      entry(REWARDS + "contract/AICoreReward", Set.of("<init>()V")),
      entry(REWARDS + "creators/AoTDContractRewardCreatorManager",
          Set.of("pickAdditionalRewardsForContract(" + CONTRACT + "I)V")),
      entry(REWARDS + "creators/impl/rewards/GenericSpecialItemCreator",
          Set.of("addNewRewardToContract(" + CONTRACT + ")V")),
      // AoTD owns its own trade route implementation. In spawnFleet only the null-seed
      // branch creates a default Random. A route carrying a seed keeps its Random(long).
      entry(TRADE + "AoTDEconomyRouteManager",
          Set.of("createData(" + MARKET + MARKET + ")L" + TRADE + "AoTDEconomyFleetAssigmentAI$AoTDEconomyRouteData;",
              "addRouteFleetIfPossible()V", "capGeneratedCargoAmount(I)I", "spawnFleet(" + ROUTE + ")" + FLEET,
              "setDelayAndSendMessage(" + ROUTE + "Ljava/lang/String;)V")),
      entry("data/scripts/intel/SexWreckWranglerListener",
          Set.of("reportEconomyTick(I)V", "generateWreck(" + TOKEN + SYSTEM + ")V",
              "addDerelict(" + SYSTEM + TOKEN + "Ljava/lang/String;"
                  + "Lcom/fs/starfarer/api/impl/campaign/rulecmd/salvage/special/ShipRecoverySpecial$ShipCondition;FZF)"
                  + TOKEN)),
      entry(CRATES, Set.of("generateCrates()V")),
      entry(FREEHOLD, Set.of("spawnFreeholdBase" + SECTOR, "despawnBase()V")),
      entry("data/scripts/DRAPE_FleetTransmogrifier", Set.of("reportFleetSpawned(" + FLEET + ")V")),
      entry(FOG, Set.of("<init>()V")),
      // Each Polaris industry rolls alpha first and beta only when alpha failed.
      entry("data/scripts/util/PLSP_Util",
          Set.of("addMarketplace(Ljava/lang/String;" + TOKEN + "I" + "Ljava/util/ArrayList;".repeat(3) + "FZZZ)"
              + MARKET)),
      entry(YARDS, Set.of("<init>()V")),
      // Only when $IndEvo_MeteorRandom is missing from the sector's persistent data.
      entry("indevo/exploration/meteor/MeteorSwarmManager", Set.of("getRandom()Ljava/util/Random;")),
      entry(PETS, Set.of("entities(Ljava/lang/String;)Ljava/util/List;")),
      entry(VAULTS,
          Set.of("generatePreCollapseFacilities()V", "spawnVeilPlanet()V",
              "getMegastructureSystems(Ljava/util/List;)Ljava/util/List;", "assignGenericFacilities()V",
              "setIndustriesOnModdedPlanets()V")),
      entry(RO_NOMADS, Set.of("pickSystemForRoiderBase()" + SYSTEM)),
      entry(RO_NAMES,
          Set.of("pickPrefix(L" + RO_NAMES + "$Type;)Ljava/lang/String;",
              "pickPostfix(L" + RO_NAMES + "$Type;)Ljava/lang/String;", "pickSuffixType()L" + RO_NAMES + "$Suffix;",
              "pickSuffix(L" + RO_NAMES + "$Suffix;I)Ljava/lang/String;")),
      entry(BIOMES,
          Set.of("init()V", "generateAbyssalMatter()V", "generateBiomes()V",
              "findStartingPoints()Ljava/util/ArrayList;",
              "findPointRecursive(FLjava/util/ArrayList;)Lassortment_of_things/abyss/procgen/BiomeCellData;")),
      entry(WEAVER, Set.of("ZeaBossGenFleetWeaver(" + FLEET + "I)" + FLEET)),
      entry(CAPTAINS,
          Set.of("createAICaptain(Ljava/lang/String;Z)Lcom/fs/starfarer/api/characters/PersonAPI;",
              "setAICaptains(" + FLEET + ")V")),
      entry("org/selkie/zea/fleets/SpawnElysianHeart", Set.of("SpawnElysianHeart()V")),
      entry("org/selkie/zea/world/PrepareDarkDeeds", Set.of("addTT3Fleet(" + TOKEN + SYSTEM + ")V")),
      entry("wfpasm/stations/StationGenerator", Set.of("generateIfNeeded()V")),
      // The station placement field keeps StarSystemGenerator.random. Only
      // the order of its private copy of sector.getStarSystems() is unseeded.
      entry(STATIONS, Set.of("init()V")),
      entry(ARTILLERY, Set.of("placeDerelictArtilleries()V", "placeVision(" + SYSTEM + "Ljava/lang/String;)V")),
      entry("indevo/industries/derelicts/utils/RuinsManager", Set.of("placeIndustrialRuins()V")),
      // Relic creates a whole constellation when the chosen gate is outside one.
      entry("data/scripts/tools/Helpers", Set.of("findGateSystemWithPlanets()" + SYSTEM)),
      entry("Jaydee8652/JaydeeProficiencies/utils/campaign/jdp_GenerationUtils",
          Set.of("shuffleLocation(" + SYSTEM + "Ljava/lang/Boolean;Ljava/lang/Float;Ljava/lang/Float;"
              + "Ljava/lang/Float;Ljava/lang/Float;)Z")),
      // Lost.Sector draws the Frost and cache radii from LazyLib after spawning fleets.
      // The dormant fleet quality roll decides whether LazyLib advances an extra time.
      entry("lostsector/world/systems/frost/Frost",
          Set.of(GENERATE, CONDITION,
              "randomPlaceToSpawn(" + SYSTEM + "FLjava/util/LinkedHashMap;)"
                  + "Lcom/fs/starfarer/api/impl/campaign/procgen/themes/BaseThemeGenerator$EntityLocation;",
              "addStationDerelict(Ljava/lang/String;" + SYSTEM + TOKEN + "FFF)" + TOKEN)),
      entry("lostsector/util/MiscLS", Set.of("addDormant(" + TOKEN + "Ljava/lang/String;FFFFFFII)" + TOKEN)),
      entry("lostsector/world/systems/outpost/Outpost", Set.of(GENERATE)),
      entry("lostsector/ModPlugin", Set.of("onNewGameAfterProcGen()V", "onNewGameAfterTimePass()V")),
      entry("lostsector/campaign/fleets/bounties/MothershipSpawner",
          Set.of("getMothershipBaseLocation()" + TOKEN, "getRandomSystemWithBlacklist(Ljava/util/Random;)" + SYSTEM)),
      entry("lostsector/world/systems/cache/Cache", Set.of("createCacheLoc(FFF)Lorg/lwjgl/util/vector/Vector2f;")));
  private static final String RANDOM = "java/util/Random";
  private static final ClassDesc RNG = ClassDesc.ofInternalName(RANDOM);
  private static final ClassDesc HERE = ClassDesc.of("CampaignRandom");
  private static final boolean TRACE = Boolean.getBoolean("traceCallers");
  private static final ClassDesc GENERATION = ClassDesc.of("CampaignGenerators");
  private static volatile Throwable failure;

  static void check() {
    if (failure != null) throw new IllegalStateException("World RNG transform failed", failure);
  }

  private static boolean eligible(String name) {
    return name.startsWith("com/fs/starfarer/campaign/") || name.startsWith("com/fs/starfarer/api/impl/campaign/")
        || name.startsWith("com/fs/starfarer/api/util/") || name.startsWith("com/fs/starfarer/util/")
        || name.equals(LAZY) || GENERATORS.containsKey(name) || name.startsWith("org/magiclib/util/")
        || name.startsWith("data/world/") || name.startsWith("data/campaign/") || name.startsWith("data/scripts/world/")
        || name.startsWith("data/scripts/campaign/") || name.startsWith("exerelin/world/")
        || name.startsWith("exerelin/campaign/") || name.startsWith("org/widehorizons/campaign/")
        || name.startsWith("data/scripts/") && name.endsWith("ModPlugin");
  }

  private static boolean economyListener(ClassModel model) {
    for (var i : model.interfaces())
      if (i.name().equalsString("com/fs/starfarer/api/campaign/listeners/EconomyTickListener")) return true;
    return false;
  }

  private static boolean hasCalls(ClassModel model) {
    for (var entry : model.constantPool()) {
      if (entry instanceof Utf8Entry u && (u.equalsString("random") || u.equalsString("shuffle")
          || u.equalsString(RANDOM) || u.equalsString("genRandomSeed") || u.equalsString("randomUUID")))
        return true;
    }
    return false;
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  // A retransform normally provides fresh bytes. A redefine may supply an already routed
  // method, including the original Random() call in its inactive branch.
  private static boolean routed(CodeModel body) {
    for (var e : body) if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals("CampaignRandom"))
      return true;
    return false;
  }

  private static boolean miscRandom(FieldInstruction f) {
    return f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(MISC) && f.name().equalsString("random")
        && f.type().equalsString("Ljava/util/Random;");
  }

  // Only shuffle(list, Misc.random) and the Vaults encounter type
  // selected by Misc.random.nextInt(types.size()). Do not redirect star seeds.
  private static void verifyListChoices(CodeModel body, String method) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int shuffles = 0, selections = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (!(ops.get(j) instanceof FieldInstruction f) || !miscRandom(f)) continue;
      if (ops.get(j + 1) instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
          && i.owner().asInternalName().equals("java/util/Collections") && i.name().equalsString("shuffle")
          && i.type().equalsString("(Ljava/util/List;Ljava/util/Random;)V"))
        shuffles++;
      else if (ops.get(j + 1) instanceof LoadInstruction l && l.slot() == 4
          && ops.get(j + 2) instanceof InvokeInstruction size && size.owner().asInternalName().equals("java/util/List")
          && size.name().equalsString("size") && size.type().equalsString("()I")
          && ops.get(j + 3) instanceof InvokeInstruction call && call.owner().asInternalName().equals(RANDOM)
          && call.name().equalsString("nextInt") && call.type().equalsString("(I)I"))
        selections++;
      else throw new IllegalStateException("Unknown list source in " + method);
    }
    if (shuffles != 1 || selections != (method.equals("assignGenericFacilities") ? 1 : 0))
      throw new IllegalStateException("Unexpected list choices in " + method);
  }

  private static boolean defaultAllocation(java.util.List<? extends CodeElement> ops, int write) {
    return write >= 3 && ops.get(write - 3) instanceof NewObjectInstruction n
        && n.className().asInternalName().equals(RANDOM) && ops.get(write - 2) instanceof Instruction d
        && d.opcode() == Opcode.DUP && ops.get(write - 1) instanceof InvokeInstruction i
        && i.opcode() == Opcode.INVOKESPECIAL && i.owner().asInternalName().equals(RANDOM)
        && i.name().equalsString("<init>") && i.type().equalsString("()V");
  }

  // Both ApproLight plugins use these two implicit draws for the same three
  // wrecks. Verify the shared library but keep its unrelated callers unchanged.
  private static void verifyApproLight(ClassModel model) {
    int writes = 0, methods = 0;
    for (var m : model.methods()) {
      if (m.code().isEmpty()) continue;
      var ops =
          m.code().get().elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
      for (int j = 0; j < ops.size(); j++) {
        if (ops.get(j) instanceof FieldInstruction f && f.opcode() == Opcode.PUTSTATIC
            && f.owner().asInternalName().equals(APPRO_MATH) && f.name().equalsString("RANDOM")) {
          if (!m.methodName().equalsString("<clinit>") || !defaultAllocation(ops, j))
            throw new IllegalStateException("ApproLight RNG initializer changed");
          writes++;
        }
      }
      String method = m.methodName().stringValue() + m.methodType().stringValue();
      boolean angle = method.equals("getRandomAngle()F");
      if (!angle && !method.equals("roll()Z")) continue;
      if (ops.size() != (angle ? 5 : 3)
          || !(ops.get(0) instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
              && f.owner().asInternalName().equals(APPRO_MATH) && f.name().equalsString("RANDOM")
              && f.type().equalsString("Ljava/util/Random;"))
          || !(ops.get(1) instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEVIRTUAL
              && i.owner().asInternalName().equals(RANDOM)
              && (i.name().stringValue() + i.type().stringValue()).equals(angle ? "nextFloat()F" : "nextBoolean()Z"))
          || angle && (!(ops.get(2) instanceof ConstantInstruction k && Float.valueOf(360).equals(k.constantValue()))
              || ops.get(3).opcode() != Opcode.FMUL)
          || ops.getLast().opcode() != (angle ? Opcode.FRETURN : Opcode.IRETURN))
        throw new IllegalStateException("ApproLight RNG wrapper changed");
      methods++;
    }
    if (writes != 1 || methods != 2) throw new IllegalStateException("ApproLight RNG source changed");
  }

  // UAF passes Misc.random directly to pickUncommonLocation alongside a system,
  // a radius and an empty exclusion set. Keep explicit generators and aliases alone.
  private static boolean crateLocation(CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int reads = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (hasExplicitSeedOrState(ops.get(j))) return false;
      if (!(ops.get(j) instanceof FieldInstruction f && miscRandom(f))) continue;
      if (j + 6 >= ops.size() || !(ops.get(j + 1) instanceof LoadInstruction)
          || !(ops.get(j + 2) instanceof ConstantInstruction k && k.constantValue() instanceof Float)
          || !(ops.get(j + 3) instanceof NewObjectInstruction n
              && n.className().asInternalName().equals("java/util/HashSet"))
          || !(ops.get(j + 4) instanceof Instruction d && d.opcode() == Opcode.DUP)
          || !(ops.get(j + 5) instanceof InvokeInstruction c && c.name().equalsString("<init>")
              && c.type().equalsString("()V"))
          || !(ops.get(j + 6) instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals(THEME) && i.name().equalsString("pickUncommonLocation")
              && i.type()
                  .equalsString("(Ljava/util/Random;" + SYSTEM + "FLjava/util/Set;)L" + THEME + "$EntityLocation;")))
        return false;
      reads++;
    }
    return reads == 1;
  }

  // The private generator is shared by base placement and the delay after despawn.
  // Check the whole field's lifetime. Keep <clinit> and all off-owner reads intact.
  private static boolean freeholdField(FieldInstruction f) {
    return f.owner().asInternalName().equals(FREEHOLD) && f.name().equalsString("random")
        && f.type().equalsString("Ljava/util/Random;");
  }

  private static boolean defaultFreeholdSource(ClassModel model) {
    if (model.fields().stream()
        .noneMatch(f -> f.fieldName().equalsString("random")
            && f.flags().flagsMask() == (ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
            && f.fieldType().equalsString("Ljava/util/Random;")))
      return false;
    int writes = 0, spawn = 0, despawn = 0;
    for (var m : model.methods()) {
      if (m.code().isEmpty()) continue;
      var body = m.code().get();
      if (routed(body)) return false;
      var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
      String method = m.methodName().stringValue() + m.methodType().stringValue();
      for (int j = 0; j < ops.size(); j++) {
        if (!(ops.get(j) instanceof FieldInstruction f && freeholdField(f))) continue;
        if (f.opcode() == Opcode.PUTSTATIC && method.equals("<clinit>()V") && defaultAllocation(ops, j)) {
          writes++;
          continue;
        }
        if (f.opcode() != Opcode.GETSTATIC || !GENERATORS.get(FREEHOLD).contains(method)) return false;
        boolean delay = method.equals("despawnBase()V");
        int distance = delay ? 2 : spawn < 3 ? 3 : 1;
        if (j + distance >= ops.size() || !(ops.get(j + distance) instanceof InvokeInstruction i)
            || i.opcode() != Opcode.INVOKEVIRTUAL || !i.owner().asInternalName().equals(RANDOM)
            || !(i.name().stringValue() + i.type().stringValue())
                .equals(distance == 1 ? "nextFloat()F" : "nextInt(I)I"))
          return false;
        if (delay) despawn++;
        else spawn++;
      }
    }
    return writes == 1 && spawn == 6 && despawn == 1;
  }

  // One ordinary Random per new weather listener or salvage yard. Keep the
  // instance for later ticks and let persistent yards restore it on load.
  private static boolean defaultFieldSource(String name, CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int allocations = 0, writes = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (ops.get(j) instanceof InvokeInstruction i && i.owner().asInternalName().equals(RANDOM)) {
        if (!i.name().equalsString("<init>") || !i.type().equalsString("()V")) return false;
        allocations++;
      }
      if (ops.get(j) instanceof FieldInstruction f && f.owner().asInternalName().equals(name)
          && f.name().equalsString("random") && f.opcode() == Opcode.PUTFIELD) {
        if (!f.type().equalsString("Ljava/util/Random;") || !defaultAllocation(ops, j)) return false;
        writes++;
      }
    }
    return allocations == 1 && writes == 1;
  }

  // MagicLib supplies Misc.random directly to the factory, including retries
  // for a requested gender. Leave all caller-supplied officer RNGs intact.
  private static boolean officer(FieldInstruction f, InvokeInstruction call) {
    return miscRandom(f) && call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals(OFFICERS)
        && call.name().equalsString("createOfficer")
        && call.type().equalsString("(Lcom/fs/starfarer/api/campaign/FactionAPI;IL" + OFFICERS
            + "$SkillPickPreference;Z" + FLEET + "ZZILjava/util/Random;)" + PERSON);
  }

  private static boolean direct(String caller, FieldInstruction field, InvokeInstruction invoke) {
    String holder = field.owner().asInternalName();
    return field.opcode() == Opcode.GETSTATIC && field.type().equalsString("Ljava/util/Random;")
        && ((holder.equals(MISC) && field.name().equalsString("random"))
            || (caller.equals("originem/al/scripts/world/systems/Agustin") && holder.equals(APPRO_MATH)
                && field.name().equalsString("RANDOM"))
            || (holder.equals(LAZY) && field.name().equalsString("rng")))
        && invoke.opcode() == Opcode.INVOKEVIRTUAL && invoke.owner().asInternalName().equals(RANDOM)
        && invoke.name().stringValue().startsWith("next") && invoke.type().stringValue().startsWith("()");
  }

  // Follow generation callbacks and their same-class helpers. Package membership
  // alone includes rendering, sound and market listeners.
  private static Set<String> generationMethods(ClassModel model, boolean world) {
    String owner = model.thisClass().asInternalName();
    var methods = new java.util.HashMap<String, MethodModel>();
    var candidates = new java.util.ArrayDeque<String>();
    for (var m : model.methods()) {
      String method = m.methodName().stringValue(), desc = m.methodType().stringValue();
      if (method.startsWith("<") || desc.contains("Ljava/util/Random;")
          || owner.startsWith(DEPTHS) && desc.contains("Lkotlin/random/Random;") || m.code().isEmpty())
        continue;
      methods.put(method + desc, m);
      boolean captain = MAGIC_CAPTAINS.contains(owner) && method.equals("createCaptain")
          && m.methodTypeSymbol().parameterCount() == 14 && desc.endsWith(")" + PERSON);
      boolean commander = owner.equals("org/magiclib/campaign/MagicFleetBuilder") && method.equals("createFleet")
          && m.methodTypeSymbol().parameterCount() == 21 && desc.endsWith(")" + FLEET);
      // The abyss manager delegates cell claims and the distribution of
      // lightsources and wrecks to the biome implementations.
      boolean biome = owner.startsWith(DEPTHS + "biomes/")
          && (desc.equals("()V") && (method.equals("init") || method.equals("preDepthScan"))
              // BaseAbyssBiome.spawnDefenseFleet$default dispatches to the concrete biome.
              || method.equals("spawnDefenseFleet") && desc.equals("(" + TOKEN + "F)" + FLEET)
              || owner.equals(DEPTHS + "biomes/BaseAbyssBiome")
                  && (method.startsWith("pickAndClaim") || method.equals("pickOrbit")));
      boolean entity = owner.equals(DEPTHS + "AbyssProcgenUtils") && desc.endsWith(")" + TOKEN)
          && (method.equals("spawnEntityAtOrbitOrLightsource") || method.equals("createDerelictShip")
              || method.equals("createRandomDerelictShip"));
      if (biome || entity || captain || commander || desc.equals(SECTOR)
          || m.flags().has(java.lang.reflect.AccessFlag.STATIC)
              && desc.equals("(Lcom/fs/starfarer/api/campaign/PlanetAPI;)V")
          || desc.equals("()V") && (method.equals("onNewGameAfterProcGen") || world
              && (method.equals("generate") || method.equals("populateEntities") || method.startsWith("spawn"))))
        candidates.add(method + desc);
    }
    var result = new java.util.HashSet<String>();
    while (!candidates.isEmpty()) {
      var signature = candidates.remove();
      var m = methods.remove(signature);
      if (m == null) continue;
      var body = m.code().orElseThrow();
      if (body.elementStream().anyMatch(CampaignRandomCalls::hasExplicitSeedOrState)
          && !localDefenseFleet(owner, signature, body))
        continue;
      result.add(signature);
      for (var op : body) if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals(owner))
        candidates.add(i.name().stringValue() + i.type().stringValue());
    }
    return result.isEmpty() ? null : result;
  }

  // RAT supplies the same new Random() to FleetFactory and to later equipment rolls.
  // Permit only a single FleetParamsV3.random write from that local. Keep every other
  // exclusion, including seeded constructors, setSeed, additional stores and statics.
  private static boolean localDefenseFleet(String owner, String signature, CodeModel body) {
    if (!owner.startsWith(DEPTHS + "biomes/SeaOf") || !signature.equals("spawnDefenseFleet(" + TOKEN + "F)" + FLEET))
      return false;
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int stores = 0, writes = 0;
    for (int j = 0; j < ops.size(); j++) {
      var op = ops.get(j);
      if (op instanceof StoreInstruction s && s.slot() == 3) {
        if (!defaultAllocation(ops, j)) return false;
        stores++;
      }
      if (!hasExplicitSeedOrState(op)) continue;
      if (!(op instanceof FieldInstruction f && f.opcode() == Opcode.PUTFIELD
          && f.owner().asInternalName().equals("com/fs/starfarer/api/impl/campaign/fleets/FleetParamsV3")
          && f.name().equalsString("random") && stores == 1 && ops.get(j - 1) instanceof LoadInstruction source
          && source.slot() == 3))
        return false;
      writes++;
    }
    return writes == 1 && stores == 1;
  }

  private static boolean hasExplicitSeedOrState(CodeElement e) {
    if (e instanceof FieldInstruction f) return f.opcode() == Opcode.PUTSTATIC
        || f.opcode() == Opcode.PUTFIELD && f.type().equalsString("Ljava/util/Random;");
    return e instanceof InvokeInstruction i && i.owner().asInternalName().equals(RANDOM)
        && (i.name().equalsString("setSeed") || i.name().equalsString("<init>") && !i.type().equalsString("()V"));
  }

  private static boolean route(CodeBuilder b, String name, String method, String key, InvokeInstruction call) {
    var owner = call.owner().asInternalName();
    if (call.opcode() == Opcode.INVOKESTATIC) {
      if (owner.equals("java/lang/Math") && call.name().equalsString("random") && call.type().equalsString("()D")) {
        boolean shared = name.equals(INTERVAL) && (method.equals("nextInterval") || method.equals("randomize"))
            || name.equals(PICKER) && method.equals("pick");
        b.ldc(key + "/draw").invokestatic(HERE, shared ? "libraryDraw" : "draw", sig("(Ljava/lang/String;)D"));
        return true;
      }
      if (owner.equals("java/util/Collections") && call.name().equalsString("shuffle")
          && call.type().equalsString("(Ljava/util/List;)V")) {
        b.ldc(key + "/shuffle").invokestatic(HERE, "shuffle", sig("(Ljava/util/List;Ljava/lang/String;)V"));
        return true;
      }
      if (name.equals(MISC) && method.equals("genUID") && owner.equals("java/util/UUID")
          && call.name().equalsString("randomUUID") && call.type().equalsString("()Ljava/util/UUID;")) {
        b.invokestatic(HERE, "gameId", call.typeSymbol());
        return true;
      }
    }
    if (call.opcode() == Opcode.INVOKESPECIAL && owner.equals(RANDOM) && call.name().equalsString("<init>")
        && call.type().equalsString("()V")) {
      b.invokestatic(HERE, "active", sig("()Z"));
      seedConstructor(b, key, call);
      return true;
    }
    return false;
  }

  private static void seedConstructor(CodeBuilder b, String key, InvokeInstruction call) {
    b.ifThenElse(yes -> yes.ldc(key + "/new").invokestatic(HERE, "nextSeed", sig("(Ljava/lang/String;)J"))
        .invokespecial(RNG, "<init>", sig("(J)V")), no -> no.with(call));
  }

  // Helper.getRandom() returns Misc.random ?: Random(). Verify the actual loaded
  // getter, but leave it and all other callers untouched.
  private static void verifyRoiderSource(ClassModel model) {
    var body = model.methods().stream()
        .filter(m -> m.methodName().equalsString("getRandom") && m.methodType().equalsString("()Ljava/util/Random;"))
        .findFirst().orElseThrow().code().orElseThrow();
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    if (ops.size() != 8 || !(ops.get(0) instanceof FieldInstruction f) || f.opcode() != Opcode.GETSTATIC
        || !f.owner().asInternalName().equals(MISC) || !f.name().equalsString("random")
        || !f.type().equalsString("Ljava/util/Random;") || ops.get(1).opcode() != Opcode.DUP
        || ops.get(2).opcode() != Opcode.IFNONNULL || ops.get(3).opcode() != Opcode.POP
        || !(ops.get(4) instanceof NewObjectInstruction n) || !n.className().asInternalName().equals(RANDOM)
        || ops.get(5).opcode() != Opcode.DUP || !(ops.get(6) instanceof InvokeInstruction i)
        || !i.owner().asInternalName().equals(RANDOM) || !i.name().equalsString("<init>")
        || !i.type().equalsString("()V") || ops.get(7).opcode() != Opcode.ARETURN)
      throw new IllegalStateException("Roider RNG source changed");
  }

  private static boolean roiderSource(InvokeInstruction i) {
    return i.opcode() == Opcode.INVOKEVIRTUAL && i.owner().asInternalName().equals(RO_HELPER)
        && i.name().equalsString("getRandom") && i.type().equalsString("()Ljava/util/Random;");
  }

  private static boolean pickerConstructor(Instruction e) {
    return e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESPECIAL
        && i.owner().asInternalName().equals(PICKER) && i.name().equalsString("<init>")
        && i.type().equalsString("(Ljava/util/Random;)V");
  }

  // createThreatFleet's nullable fifth argument wins. Only route the GETSTATIC
  // in the compiler's local = random; if (local == null) local = Misc.random.
  private static void verifyThreatDefault(CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int sources = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (!(ops.get(j) instanceof FieldInstruction f && miscRandom(f))) continue;
      if (j < 4 || j + 1 >= ops.size() || !(ops.get(j - 4) instanceof LoadInstruction argument && argument.slot() == 5)
          || !(ops.get(j - 3) instanceof StoreInstruction copy && copy.slot() == 6)
          || !(ops.get(j - 2) instanceof LoadInstruction local && local.slot() == 6)
          || !(ops.get(j - 1) instanceof BranchInstruction branch && branch.opcode() == Opcode.IFNONNULL)
          || !(ops.get(j + 1) instanceof StoreInstruction store && store.slot() == 6)
          || !(body instanceof java.lang.classfile.attribute.CodeAttribute code)
          || code.labelToBci(branch.target()) != ops.subList(0, j + 2).stream().map(Instruction.class::cast)
              .mapToInt(Instruction::sizeInBytes).sum())
        throw new IllegalStateException("Unknown threat fleet RNG fallback");
      sources++;
    }
    if (sources != 1) throw new IllegalStateException("Expected one threat fleet RNG fallback");
  }

  private static void verifyRoiderUses(CodeModel body, String method) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int slot = switch (method) {
      case "pickSystemForRoiderBase" -> 1;
      case "pickSuffix" -> 4;
      default -> -1;
    };
    int sources = 0, stores = 0, uses = 0;
    for (int at = 0; at < ops.size(); at++) {
      var op = ops.get(at);
      if (op instanceof InvokeInstruction i && roiderSource(i)) {
        sources++;
        if (method.equals("hasOrganics") || method.equals("hasRareOre") || method.equals("hasVolatiles")) {
          if (ops.get(at + 1) instanceof InvokeInstruction draw && draw.opcode() == Opcode.INVOKEVIRTUAL
              && draw.owner().asInternalName().equals(RANDOM) && draw.name().equalsString("nextBoolean")
              && draw.type().equalsString("()Z"))
            uses++;
        } else if (slot < 0 && pickerConstructor(ops.get(at + 1))) uses++;
        if (slot >= 0 && ops.get(at + 1) instanceof StoreInstruction s && s.slot() == slot) uses++;
      }
      if (op instanceof StoreInstruction s && s.slot() == slot) stores++;
      if (!(op instanceof LoadInstruction l) || l.slot() != slot) continue;
      if (slot == 4 && ops.get(at + 1).opcode() == Opcode.ILOAD_3 && ops.get(at + 2) instanceof InvokeInstruction i
          && i.owner().asInternalName().equals(RANDOM) && i.name().equalsString("nextInt")
          && i.type().equalsString("(I)I"))
        uses++;
      else if (slot == 1
          && (uses < 3 ? pickerConstructor(ops.get(at + 1)) : ops.get(at + 1) instanceof LoadInstruction system
              && system.slot() == 5 && ops.get(at + 8) instanceof InvokeInstruction i && roiderLocations(i)))
        uses++;
      else throw new IllegalStateException("Unexpected Roider RNG use in " + method);
    }
    if (sources != 1 || stores != (slot < 0 ? 0 : 1) || uses != (slot < 0 ? 1 : 4))
      throw new IllegalStateException("Unexpected Roider RNG flow in " + method);
  }

  private static boolean roiderLocations(InvokeInstruction i) {
    return i.opcode() == Opcode.INVOKESTATIC && i.name().equalsString("getLocations")
        && i.owner().asInternalName().equals(THEME) && i.type().equalsString(
            "(Ljava/util/Random;" + SYSTEM + "Ljava/util/Set;FLjava/util/LinkedHashMap;)L" + PICKER + ";");
  }

  // The same local generator controls both the count and RC10's weighted picks.
  private static byte[] startingDamage(ClassFile cf, ClassModel model) {
    String desc = "(Ljava/lang/String;Lcom/fs/starfarer/api/fleet/FleetMemberAPI;II)V";
    var method =
        model
            .methods().stream().filter(m -> m.methodName().equalsString("damageShip")
                && m.methodType().equalsString(desc) && m.flags().has(java.lang.reflect.AccessFlag.STATIC))
            .findFirst().orElseThrow();
    var body = method.code().orElseThrow();
    if (routed(body)) return null;
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    if (ops.size() != 30 || !defaultAllocation(ops, 10)
        || !(ops.get(10) instanceof StoreInstruction store && store.slot() == 6)
        || !(ops.get(19) instanceof LoadInstruction count && count.slot() == 6)
        || !(ops.get(22) instanceof InvokeInstruction roll && roll.owner().asInternalName().equals(STARPOCALYPSE)
            && roll.name().equalsString("getNumberOfDmods") && roll.type().equalsString("(Ljava/util/Random;II)I"))
        || !(ops.get(27) instanceof LoadInstruction picks && picks.slot() == 6)
        || !(ops.get(28) instanceof InvokeInstruction add && add.name().equalsString("addDMods")
            && add.owner().asInternalName().equals("com/fs/starfarer/api/impl/campaign/DModManager")
            && add.type().equalsString("(Lcom/fs/starfarer/api/combat/ShipVariantAPI;ZILjava/util/Random;)V")))
      throw new IllegalStateException("Unknown Starpocalypse starting damage RNG");
    String key = STARPOCALYPSE + ".damageShip" + desc;
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method, new CodeTransform() {
      int position;
      public void accept(CodeBuilder b, CodeElement e) {
        if (e instanceof Instruction && position++ == 9) {
          // ShipDamager.apply also serves submarkets, even during sector creation.
          b.invokestatic(HERE, "generating", sig("()Z")).ldc("player fleet").aload(0)
              .invokevirtual(ClassDesc.of("java.lang.String"), "equals", sig("(Ljava/lang/Object;)Z")).iand();
          seedConstructor(b, key, (InvokeInstruction) e);
        } else b.with(e);
      }
    }));
  }

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    if (name.equals(STARPOCALYPSE)) {
      var cf = ScriptHierarchy.reader(loader);
      return startingDamage(cf, cf.parse(input));
    }
    if (name.equals(LORD_UTILS)) {
      var model = ClassFile.of().parse(input);
      var ops = model.methods().stream().filter(m -> m.methodName().equalsString("<clinit>")).findFirst().orElseThrow()
          .code().orElseThrow().elementStream().filter(Instruction.class::isInstance).toList();
      int sites = 0;
      for (int j = 0; j < ops.size(); j++) if (ops.get(j) instanceof FieldInstruction f
          && f.opcode() == Opcode.PUTSTATIC && lordSource(f) && defaultAllocation(ops, j))
        sites++;
      if (sites != 1 || model.fields().stream()
          .noneMatch(f -> f.fieldName().equalsString("rand") && f.flags().has(java.lang.reflect.AccessFlag.FINAL)))
        throw new IllegalStateException("Changed StarLords default RNG");
      return null;
    }
    if (name.equals(APPRO_MATH)) {
      verifyApproLight(ClassFile.of().parse(input));
      return null;
    }
    if (name.equals(RO_HELPER)) {
      verifyRoiderSource(ClassFile.of().parse(input));
      return null;
    }
    boolean known = eligible(name);
    boolean world = name.startsWith("world/") || name.contains("/world/") || name.contains("/procgen/");
    boolean discover = !name.contains("$") && (world || name.startsWith("data/") || name.endsWith("Plugin")
        || name.contains("/scripts/") || name.contains("/campaign/") || name.contains("/systems/"));
    // Check direct listener interfaces without defining classes or walking their hierarchies.
    var model = ClassFile.of().parse(input);
    boolean economy = !known && !name.startsWith("com/fs/starfarer/") && economyListener(model);
    if (!known && !discover && !economy) return null;
    var cf = ScriptHierarchy.reader(loader);
    if (name.equals(FREEHOLD) && !defaultFreeholdSource(model)) return null;
    boolean master = name.equals(APPRO) || name.equals(APPRO_PLUS);
    if (!master && !name.equals(EXECUTIVES) && !name.equals(ARK) && !name.equals(RO_NAMES) && !name.equals(RO_NOMADS)
        && !name.equals(RO_RESOURCES) && !name.startsWith(DEPTHS) && !hasCalls(model))
      return null;
    var target = known ? GENERATORS.get(name) : discover ? generationMethods(model, world) : null;
    if (!known && target == null && !economy) return null;
    boolean[] changed = {false};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethods((mb, element) -> {
      if (!(element instanceof CodeModel body)) {
        mb.with(element);
        return;
      }
      var owner = body.parent().orElseThrow();
      String method = owner.methodName().stringValue();
      if (name.equals(NEBULA) && method.equals("<clinit>") && !routed(body)) {
        var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
        int writes = 0;
        for (int j = 0; j < ops.size(); j++) {
          if (!(ops.get(j) instanceof FieldInstruction f && nebulaField(f) && f.opcode() == Opcode.PUTSTATIC)) continue;
          if (!defaultAllocation(ops, j)) throw new IllegalStateException("Unknown nebula RNG");
          writes++;
        }
        if (writes != 1) throw new IllegalStateException("Expected one nebula default");
        mb.transformCode(body, (b, e) -> {
          if (e instanceof FieldInstruction f && nebulaField(f) && f.opcode() == Opcode.PUTSTATIC)
            b.dup().invokestatic(HERE, "nebulaDefault", sig("(Ljava/util/Random;)V"));
          b.with(e);
        });
        changed[0] = true;
        return;
      }
      boolean threat = name.equals(WASTES) && method.equals("createThreatFleet")
          && owner.methodType().equalsString("(IIILcom/fs/starfarer/api/impl/combat/threat/"
              + "DisposableThreatFleetManager$FabricatorEscortStrength;Ljava/util/Random;)" + FLEET);
      String signature = method + owner.methodType().stringValue();
      boolean selected = threat || (target == null ? known : target.contains(signature));
      boolean listener = !selected && economy
          && (signature.equals("reportEconomyMonthEnd()V") || signature.equals("reportEconomyTick(I)V"))
          && body.elementStream().noneMatch(CampaignRandomCalls::hasExplicitSeedOrState);
      if (method.equals("<clinit>") || !selected && !listener || routed(body)
          || (name.equals(FOG) || name.equals(YARDS)) && !defaultFieldSource(name, body)) {
        mb.with(element);
        return;
      }
      String key = name + "." + signature;
      if (listener) {
        mb.transformCode(body, (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESPECIAL
              && i.owner().asInternalName().equals(RANDOM) && i.name().equalsString("<init>")
              && i.type().equalsString("()V")) {
            b.invokestatic(HERE, "simulating", sig("()Z"));
            seedConstructor(b, key, i);
            changed[0] = true;
          } else b.with(e);
        });
        return;
      }
      if (name.equals(FOG) || name.equals(YARDS)) {
        mb.transformCode(body, (b, e) -> {
          if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals(RANDOM)
              && route(b, name, method, key, i))
            changed[0] = true;
          else b.with(e);
        });
        return;
      }
      if (threat) verifyThreatDefault(body);
      if (master) {
        mb.transformCode(body, (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals(APPRO_MATH)
              && (i.name().equalsString("getRandomAngle") && i.type().equalsString("()F")
                  || i.name().equalsString("roll") && i.type().equalsString("()Z"))) {
            boolean angle = i.name().equalsString("getRandomAngle");
            b.getstatic(i.owner().asSymbol(), "RANDOM", RNG).ldc(key + "/direct")
                .invokestatic(HERE, "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"))
                .invokevirtual(RNG, angle ? "nextFloat" : "nextBoolean", i.typeSymbol());
            if (angle) b.ldc(360f).fmul();
            changed[0] = true;
          } else b.with(e);
        });
        return;
      }
      if (name.equals(FREEHOLD)) {
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && freeholdField(f)) b.ldc(FREEHOLD + ".random/direct").invokestatic(HERE,
              "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      boolean promotion = name.equals("com/fs/starfarer/api/impl/campaign/FleetEncounterContext")
          && method.equals("addPotentialOfficer") && owner.methodType().equalsString("()V");
      // The browser seeds its private Random(long) from Misc.random.nextLong().
      // Route only the ambient source, including the four reward draws. Keep
      // the private RNG, all explicit arguments, shuffle order and flavour UI.
      if (name.startsWith(CONTRACTS) && target != null && GENERATORS.containsKey(name)) {
        if (body.elementStream().filter(e -> e instanceof FieldInstruction f && miscRandom(f)).count() != 1)
          throw new IllegalStateException("Changed contract random source " + key);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) b.ldc(key + "/direct").invokestatic(HERE, "direct",
              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      if (name.equals(SPECIAL_CACHES) || name.equals(FORTIFIED_CACHES) || name.equals(CACHE_MATH)) {
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) {
            b.invokestatic(HERE, "generating", sig("()Z")).ifThen(yes -> yes.ldc(key + "/direct").invokestatic(HERE,
                "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;")));
            changed[0] = true;
          }
        });
        return;
      }
      if (promotion || name.equals(PETS) || name.equals(VAULTS)
          && (method.equals("assignGenericFacilities") || method.equals("getMegastructureSystems"))) {
        if (promotion) verifyPromotion(body, name);
        else verifyListChoices(body, method);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) b.ldc(key + "/direct").invokestatic(HERE, "direct",
              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      if (name.equals(RO_NAMES) || name.equals(RO_NOMADS) || name.equals(RO_RESOURCES)) {
        verifyRoiderUses(body, method);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof InvokeInstruction i && roiderSource(i)) b.ldc(key + "/direct").invokestatic(HERE, "direct",
              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
          if (TRACE && name.equals(RO_NOMADS) && e instanceof InvokeInstruction i && roiderLocations(i))
            b.aload(1).aload(5).invokestatic(GENERATION, "traceNomad", sig("(Ljava/util/Random;Ljava/lang/Object;)V"));
        });
        changed[0] = true;
        return;
      }
      boolean nebula =
          name.equals(NEBULA) && (method.equals("genplanetarynebulas") && owner.methodType().equalsString(SECTOR)
              || method.equals("addSystemwideNebula")
                  && owner.methodType().equalsString("(" + SYSTEM + "FLjava/lang/String;)V"));
      if (name.equals(MISC) && method.equals("genRandomSeed") && owner.methodType().equalsString("()J")) {
        var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
        if (ops.size() != 4 || !longCall(ops.get(0), MISC, "seedUniquifier")
            || !longCall(ops.get(1), "java/lang/System", "nanoTime") || ops.get(2).opcode() != Opcode.LXOR
            || ops.get(3).opcode() != Opcode.LRETURN)
          throw new IllegalStateException("Unknown Misc.genRandomSeed source");
        mb.transformCode(body, (b, e) -> {
          if (e instanceof ReturnInstruction) b.invokestatic(HERE, "gameSeed", sig("(J)J"));
          b.with(e);
        });
        changed[0] = true;
        return;
      }
      if (name.equals(ARK) && method.equals("onNewGame") && owner.methodType().equalsString("()V")) {
        mb.transformCode(body, new ArkSystems());
        changed[0] = true;
        return;
      }
      boolean range = name.equals(LAZY) && method.equals("getRandomNumberInRange");
      boolean crates = name.equals(CRATES) && crateLocation(body);
      if (name.equals(LORDS)) verifyLordMarket(body);
      boolean bounded = range && owner.methodType().equalsString("(II)I");
      boolean floating = range && owner.methodType().equalsString("(FF)F");
      boolean lazyDraws = name.equals(WEAVER) || name.equals(CAPTAINS) && method.equals("createAICaptain")
          || owner.methodType().equalsString("()V") && (name.equals(ABYSS) && method.equals("GenerateUnderworld")
              || name.equals(CLOUD) && method.equals("createArc"))
          || name.equals(MPC) && method.equals("generateRandomBaryonEmitters")
              && owner.methodType().equalsString("()Ljava/util/Set;");
      boolean kotlin = name.equals(EXECUTIVES) || name.startsWith(DEPTHS) || name.equals(RELICS) || name.equals(EXOTECH)
          || name.equals(RAT_EXTENSIONS) || name.equals(MPC) && switch (method) {
            case "generateCoronaImmunityStuff", "generateFortressSystem" -> owner.methodType().equalsString("()V");
            case "generateRandomBaryonEmitters" -> owner.methodType().equalsString("()Ljava/util/Set;");
            default -> false;
          };
      if (bounded) verifyBounds(body);
      mb.transformCode(body, new CodeTransform() {
        CodeElement previous;
        boolean defaultRandom, miscBound;

        @Override
        public void accept(CodeBuilder b, CodeElement e) {
          if (e instanceof FieldInstruction f && ((crates || threat) && miscRandom(f)
              || name.equals(LORDS) && f.opcode() == Opcode.GETSTATIC && lordSource(f))) {
            b.with(f).ldc(key + "/direct").invokestatic(HERE, "direct",
                sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
            changed[0] = true;
            previous = null;
            return;
          }
          if ((nebula || MAGIC_CAPTAINS.contains(name)) && e instanceof LineNumber) {
            b.with(e);
            return;
          }
          if (bounded && e instanceof FieldInstruction f && intSource(f)) {
            // LazyLib computes an inclusive bound before nextInt. Keep both subtraction
            // orders, the equal-endpoint return and Random's rejection of bad bounds.
            previous = null;
            miscBound = false;
            b.with(f).ldc(key + "/direct").invokestatic(HERE, "lazy",
                sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
            changed[0] = true;
            return;
          }
          if (e instanceof InvokeInstruction call) {
            if (nebula && previous instanceof FieldInstruction f && nebulaField(f) && f.opcode() == Opcode.GETSTATIC
                && call.opcode() == Opcode.INVOKEVIRTUAL && call.owner().asInternalName().equals(RANDOM)
                && call.name().equalsString("nextFloat") && call.type().equalsString("()F")) {
              b.ldc(key + "/direct").invokestatic(HERE, "nebula",
                  sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
              changed[0] = true;
            } else
              if (miscBound && call.opcode() == Opcode.INVOKEVIRTUAL && call.owner().asInternalName().equals(RANDOM)
                  && call.name().equalsString("nextInt") && call.type().equalsString("(I)I")) {
                    // Keep the literal and the original nextInt, including invalid-bound exceptions.
                    b.swap().ldc(key + "/direct")
                        .invokestatic(HERE, "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"))
                        .swap();
                    changed[0] = true;
                  } else
                if (previous instanceof FieldInstruction f
                    && (direct(name, f, call)
                        || MAGIC_CAPTAINS.contains(name) && method.equals("createCaptain") && officer(f, call))
                    || lazyDraws && previous instanceof InvokeInstruction getter
                        && lazyDraw(getter, call, name.equals(WEAVER))
                    || name.equals(BULTACH) && previous instanceof InvokeInstruction source && lazySource(source)
                        && call.opcode() == Opcode.INVOKESTATIC
                        && call.owner().asInternalName().equals("java/util/Collections")
                        && call.name().equalsString("shuffle")
                        && call.type().equalsString("(Ljava/util/List;Ljava/util/Random;)V")) {
                          b.ldc(key + "/direct").invokestatic(HERE, floating ? "lazy" : "direct",
                              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
                          changed[0] = true;
                        }
            boolean implicit = defaultRandom;
            defaultRandom = false;
            miscBound = false;
            previous = call;
            if (kotlin && collection(b, key, call, implicit, name.equals(RAT_EXTENSIONS))
                || route(b, name, method, key, call)) {
              changed[0] = true;
              return;
            }
          } else {
            // Require adjacency, including the absence of a branch target or a local variable store.
            miscBound = previous instanceof FieldInstruction f && miscRandom(f) && e instanceof ConstantInstruction k
                && k.constantValue() instanceof Integer;
            defaultRandom = kotlin && previous instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                && f.owner().asInternalName().equals("kotlin/random/Random") && f.name().equalsString("Default")
                && f.type().equalsString("Lkotlin/random/Random$Default;") && e instanceof TypeCheckInstruction cast
                && cast.opcode() == Opcode.CHECKCAST && cast.type().asInternalName().equals("kotlin/random/Random");
            previous = e instanceof FieldInstruction f ? f : null;
          }
          b.with(e);
        }
      });
    }));
    return changed[0] ? out : null;
  }

  // RC10 selects the fallback before testing salvageRandom. Only replace the fallback
  // reference, leaving the explicit override, tutorial gate, probability and draw intact.
  private static void verifyPromotion(CodeModel body, String owner) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int sources = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (!(ops.get(j) instanceof FieldInstruction f && miscRandom(f))) continue;
      sources++;
      if (j + 13 >= ops.size() || !(ops.get(j + 1) instanceof StoreInstruction slot && slot.opcode() == Opcode.ASTORE)
          || ops.get(j + 2).opcode() != Opcode.ALOAD_0 || !salvage(ops.get(j + 3), owner)
          || ops.get(j + 4).opcode() != Opcode.IFNULL || ops.get(j + 5).opcode() != Opcode.ALOAD_0
          || !salvage(ops.get(j + 6), owner)
          || !(ops.get(j + 7) instanceof StoreInstruction use && use.slot() == slot.slot())
          || !(ops.get(j + 8) instanceof InvokeInstruction test
              && test.owner().asInternalName()
                  .equals("com/fs/starfarer/api/impl/campaign/tutorial/TutorialMissionIntel")
              && test.name().equalsString("isTutorialInProgress") && test.type().equalsString("()Z"))
          || ops.get(j + 9).opcode() != Opcode.IFEQ || ops.get(j + 10).opcode() != Opcode.FCONST_0
          || ops.get(j + 11).opcode() != Opcode.FSTORE
          || !(ops.get(j + 12) instanceof LoadInstruction load && load.slot() == slot.slot())
          || !(ops.get(j + 13) instanceof InvokeInstruction draw && draw.owner().asInternalName().equals(RANDOM)
              && draw.name().equalsString("nextFloat") && draw.type().equalsString("()F")))
        throw new IllegalStateException("Unknown officer promotion RNG");
    }
    if (sources != 1) throw new IllegalStateException("Expected one officer promotion RNG");
  }

  private static boolean salvage(Instruction instruction, String owner) {
    return instruction instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
        && f.owner().asInternalName().equals(owner) && f.name().equalsString("salvageRandom")
        && f.type().equalsString("Ljava/util/Random;");
  }

  private static boolean nebulaField(FieldInstruction f) {
    return f.owner().asInternalName().equals(NEBULA) && f.name().equalsString("random")
        && f.type().equalsString("Ljava/util/Random;");
  }

  private static boolean longCall(Instruction op, String owner, String name) {
    return op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals(owner) && i.name().equalsString(name) && i.type().equalsString("()J");
  }

  // Keep Kotlin's null, empty and bounds behavior. The installed shuffled overload
  // copies the input and calls Collections.shuffle; random/randomOrNull use nextInt(size).
  private static boolean collection(CodeBuilder b, String key, InvokeInstruction i, boolean implicit,
      boolean generationOnly) {
    if (i.opcode() != Opcode.INVOKESTATIC || !i.owner().asInternalName().equals("kotlin/collections/CollectionsKt"))
      return false;
    if (i.name().equalsString("shuffled") && i.type().equalsString("(Ljava/lang/Iterable;)Ljava/util/List;")) {
      b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(
          yes -> yes.ldc(key + "/shuffled")
              .invokestatic(HERE, "collectionSource", sig("(Ljava/lang/String;)Ljava/util/Random;"))
              .invokestatic(i.owner().asSymbol(), "shuffled", i.typeSymbol().insertParameterTypes(1, RNG)),
          no -> no.with(i));
      return true;
    }
    if (implicit && (i.name().equalsString("random") || i.name().equalsString("randomOrNull"))
        && i.type().equalsString("(Ljava/util/Collection;Lkotlin/random/Random;)Ljava/lang/Object;")) {
      b.invokestatic(HERE, generationOnly ? "generating" : "active", sig("()Z"))
          .ifThen(yes -> yes.pop().ldc(key + "/choice")
              .invokestatic(HERE, "collectionSource", sig("(Ljava/lang/String;)Ljava/util/Random;"))
              .invokestatic(ClassDesc.of("kotlin.random.PlatformRandomKt"), "asKotlinRandom",
                  sig("(Ljava/util/Random;)Lkotlin/random/Random;")))
          .with(i);
      return true;
    }
    return false;
  }

  private static byte[] auditCaches(ClassLoader loader, String name, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    int[] seen = {0};
    var out = cf.transformClass(cf.parse(input), ClassTransform.transformingMethods((mb, e) -> {
      if (!(e instanceof CodeModel body) || body.elementStream().anyMatch(x -> x instanceof InvokeInstruction i
          && i.name().equalsString("traceCache") && i.owner().asSymbol().equals(GENERATION))) {
        mb.with(e);
        return;
      }
      var owner = body.parent().orElseThrow();
      var method = owner.methodName().stringValue();
      boolean special =
          name.equals(SPECIAL_CACHES) && method.equals("initialize") && owner.methodType().equalsString(SECTOR);
      boolean picker = name.equals(FORTIFIED_CACHES) && method.equals("getSystemPicker")
          && owner.methodType().equalsString("(Ljava/util/Random;)L" + PICKER + ";");
      boolean selection = name.equals(FORTIFIED_CACHES) && method.equals("addCache")
          && owner.methodType().equalsString("(" + SYSTEM + "L" + PICKER + ";)V");
      if (!(special || picker || selection)) {
        mb.with(e);
        return;
      }
      var descriptor = sig("(Ljava/lang/Object;Ljava/lang/Object;)V");
      mb.transformCode(body, (b, op) -> {
        // Peek only at results already on the stack. No re-query of a live entity list.
        if (special && op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
            && i.owner().asInternalName().equals(SPECIAL_CACHES) && i.type().equalsString("(" + SYSTEM + ")V")
            && i.name().stringValue().endsWith("Cache")) {
          b.dup().ldc(i.name().stringValue()).invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
        if (picker && op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN) {
          b.dup().aconst_null().invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
        b.with(op);
        if (selection && op instanceof TypeCheckInstruction cast && cast.opcode() == Opcode.CHECKCAST
            && cast.type().asInternalName().equals(FORTIFIED_CACHES + "$LocationType")) {
          b.dup().aload(0).swap().invokestatic(GENERATION, "traceCache", descriptor);
          seen[0]++;
        }
      });
    }));
    if (seen[0] == 0) return null;
    if (seen[0] != (name.equals(SPECIAL_CACHES) ? 3 : 2))
      throw new IllegalStateException("Unknown cache placement sites in " + name);
    return out;
  }

  // This pass consumes the routed bytecode. Duplicate the receiver without changing
  // the argument stack or virtual dispatch. Only the original star RNG is logged.
  static byte[] audit(ClassLoader loader, String name, byte[] input) {
    if (name.equals(AVALI)) return auditAvali(loader, input);
    if (name.equals(SPECIAL_CACHES) || name.equals(FORTIFIED_CACHES)) return auditCaches(loader, name, input);
    if (!(name.startsWith("com/fs/starfarer/campaign/") || name.startsWith("com/fs/starfarer/api/impl/campaign/")
        || name.startsWith("com/fs/starfarer/api/util/") || name.startsWith("lostsector/") || name.equals(INDUSTRY)
        || name.equals(STATIONS) || name.equals(SALVAGE) || name.equals(ARTILLERY) || name.startsWith("org/magiclib/")
        || name.startsWith("org/selkie/")))
      return null;
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (!name.equals(INDUSTRY) && !hasCalls(model)) return null;
    boolean[] changed = {false};
    var out = cf.transformClass(model, ClassTransform.transformingMethods((mb, e) -> {
      if (!(e instanceof CodeModel body) || body.elementStream()
          .anyMatch(x -> x instanceof InvokeInstruction i
              && (i.name().equalsString("traceStar") || i.name().equalsString("traceSalvage")
                  || i.name().equalsString("traceSalvageWrite") || i.name().equalsString("traceEngineId")
                  || i.name().equalsString("traceOrbit") || i.name().equalsString("traceLocations"))
              && i.owner().asSymbol().equals(GENERATION))) {
        mb.with(e);
        return;
      }
      String method = body.parent().orElseThrow().methodName().stringValue();
      if (name.equals(THEME) && method.equals("getLocations")
          && body.parent().get().methodType().equalsString("(Ljava/util/Random;" + SYSTEM
              + "FLjava/util/LinkedHashMap;)Lcom/fs/starfarer/api/util/WeightedRandomPicker;")) {
        int[] returns = {0};
        mb.transformCode(body, (b, op) -> {
          if (op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN) {
            b.dup().aload(1).fload(2).invokestatic(GENERATION, "traceLocations",
                sig("(Ljava/lang/Object;Ljava/lang/Object;F)V"));
            returns[0]++;
          }
          b.with(op);
        });
        if (returns[0] != 1) throw new IllegalStateException("Unknown location picker");
        changed[0] = true;
        return;
      }
      if (name.equals(THEME) && method.equals("findGaps")
          && body.parent().get().methodType().equalsString("(" + TOKEN + "FFF)Ljava/util/List;")) {
        int[] returns = {0};
        mb.transformCode(body, (b, op) -> {
          // RC10's first return has no containing location. At the final one the
          // sorted obstacles (6), location (5) and returned gaps are all available.
          if (op instanceof ReturnInstruction r && r.opcode() == Opcode.ARETURN && ++returns[0] == 2)
            b.dup().aload(0).aload(5).aload(6).fload(1).fload(2).fload(3).invokestatic(GENERATION, "traceOrbit",
                sig("(Ljava/util/List;Ljava/lang/Object;Ljava/lang/Object;Ljava/util/List;FFF)V"));
          b.with(op);
        });
        if (returns[0] != 2) throw new IllegalStateException("Unknown orbit gap calculation");
        changed[0] = true;
        return;
      }
      if (name.equals("com/fs/starfarer/campaign/CampaignEngine") && method.equals("genUID")
          && body.parent().get().methodType().equalsString("()Ljava/lang/String;")) {
        int[] reads = {0};
        mb.transformCode(body, (b, op) -> {
          if (op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("java/lang/Long") && i.name().equalsString("toHexString")
              && i.type().equalsString("(J)Ljava/lang/String;")) {
            b.dup2().invokestatic(GENERATION, "traceEngineId", sig("(J)V"));
            reads[0]++;
          }
          b.with(op);
        });
        if (reads[0] != 1) throw new IllegalStateException("Unknown campaign ID source");
        changed[0] = true;
        return;
      }
      if (name.equals(MISC) && method.equals("setSalvageSpecial")
          && body.parent().get().methodType().equalsString("(" + TOKEN + "Ljava/lang/Object;)V")) {
        mb.transformCode(body, (b, op) -> {
          if (op instanceof ReturnInstruction) b.aload(0).aload(1).invokestatic(GENERATION, "traceSalvageWrite",
              sig("(Ljava/lang/Object;Ljava/lang/Object;)V"));
          b.with(op);
        });
        changed[0] = true;
        return;
      }
      boolean industry = name.equals(INDUSTRY) && method.equals("onNewGameAfterEconomyLoad");
      boolean boundary = name.equals("lostsector/ModPlugin") && method.equals("onNewGameAfterProcGen");
      mb.transformCode(body, new CodeTransform() {
        int index;
        @Override
        public void accept(CodeBuilder b, CodeElement element) {
          if (element instanceof InvokeInstruction i) {
            String op = i.name().stringValue(), descriptor = i.type().stringValue();
            if (name.equals(SALVAGE) && method.equals("init") && i.owner().asInternalName().equals(SALVAGE)
                && op.equals("addOrReplaceSpecial") && descriptor.equals("(" + TOKEN + "Ljava/util/Random;)V")) {
              b.dup2().pop().invokestatic(GENERATION, "traceSalvage", sig("(Ljava/lang/Object;)V"));
              changed[0] = true;
            }
            if (name.equals(STATIONS) && method.equals("init") && op.equals("getMarkets")
                && i.owner().asInternalName().equals("com/fs/starfarer/api/campaign/econ/EconomyAPI")
                && descriptor.equals("(Lcom/fs/starfarer/api/campaign/LocationAPI;)Ljava/util/List;")) {
              b.dup().invokestatic(GENERATION, "traceSalvage", sig("(Ljava/lang/Object;)V"));
              changed[0] = true;
            }
            if (industry && i.owner().asInternalName().startsWith("indevo/") && descriptor.equals("()V")
                && !op.equals("<init>")
                || boundary && i.opcode() == Opcode.INVOKESTATIC
                    && i.owner().asInternalName().startsWith("lostsector/")) {
              b.with(i).aconst_null().ldc("after:" + i.owner().asInternalName() + "." + op).invokestatic(GENERATION,
                  "traceStar", sig("(Ljava/util/Random;Ljava/lang/String;)V"));
              changed[0] = true;
              return;
            }
            if (i.opcode() == Opcode.INVOKEVIRTUAL && i.owner().asInternalName().equals(RANDOM)
                && (op.startsWith("next") || op.equals("setSeed"))) {
              if (descriptor.startsWith("()")) b.dup();
              else if (descriptor.startsWith("(I)") || descriptor.equals("([B)V")) b.dup2().pop();
              else if (descriptor.startsWith("(J)")) b.dup2_x1().pop2().dup_x2();
              else {
                b.with(i);
                return;
              }
              b.ldc(name + "." + method + "#" + index++ + "/" + op + descriptor).invokestatic(GENERATION, "traceStar",
                  sig("(Ljava/util/Random;Ljava/lang/String;)V"));
              changed[0] = true;
            }
          }
          b.with(element);
        }
      });
    }));
    return changed[0] ? out : null;
  }

  private static boolean lordSource(FieldInstruction field) {
    return field.owner().asInternalName().equals(LORD_UTILS) && field.name().equalsString("rand")
        && field.type().equalsString("Ljava/util/Random;");
  }

  private static void verifyLordMarket(CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).toList();
    int reads = 0;
    for (int j = 0; j < ops.size(); j++) {
      if (!(ops.get(j) instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC && lordSource(f))) continue;
      if (j + 3 >= ops.size() || !(ops.get(j + 1) instanceof LoadInstruction)
          || !(ops.get(j + 2) instanceof InvokeInstruction size && size.opcode() == Opcode.INVOKEINTERFACE
              && size.owner().asInternalName().equals("java/util/List") && size.name().equalsString("size")
              && size.type().equalsString("()I"))
          || !(ops.get(j + 3) instanceof InvokeInstruction pick && pick.opcode() == Opcode.INVOKEVIRTUAL
              && pick.owner().asInternalName().equals(RANDOM) && pick.name().equalsString("nextInt")
              && pick.type().equalsString("(I)I")))
        throw new IllegalStateException("Unknown StarLords market source");
      reads++;
    }
    if (reads != 1) throw new IllegalStateException("Unexpected StarLords market draws");
  }

  // Both floats are on the stack. Preserve the mod's explicit seed and single nextFloat().
  private static byte[] auditAvali(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    int[] comparisons = {0};
    var result = cf.transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("AddRandomTypeAvaliSubmarket")
            && m.methodType().equalsString("(Lcom/fs/starfarer/api/campaign/econ/MarketAPI;F)V")
            && !m.flags().has(java.lang.reflect.AccessFlag.STATIC), (b, e) -> {
              if (e instanceof InvokeInstruction call && call.owner().asSymbol().equals(GENERATION)
                  && call.name().equalsString("traceAvali"))
                comparisons[0] = -1;
              if (comparisons[0] >= 0 && e instanceof Instruction i
                  && (i.opcode() == Opcode.FCMPG || i.opcode() == Opcode.FCMPL)) {
                b.dup2().aload(1).fload(2).invokestatic(GENERATION, "traceAvali", sig("(FFLjava/lang/Object;F)V"));
                comparisons[0]++;
              }
              b.with(e);
            }));
    if (comparisons[0] == -1) return null;
    if (comparisons[0] != 1) throw new IllegalStateException("Unexpected Avali chance comparisons");
    return result;
  }

  // ZEA uses nextLong for each fleet seed and nextFloat for captains and wrecks.
  // Never redirect a stored source, such as the one supplied to OfficerLevelupPlugin.
  private static boolean lazySource(InvokeInstruction getter) {
    return getter.opcode() == Opcode.INVOKESTATIC && getter.owner().asInternalName().equals(LAZY)
        && getter.name().equalsString("getRandom") && getter.type().equalsString("()Ljava/util/Random;");
  }

  private static boolean lazyDraw(InvokeInstruction getter, InvokeInstruction next, boolean fleetSeed) {
    return lazySource(getter) && next.opcode() == Opcode.INVOKEVIRTUAL && next.owner().asInternalName().equals(RANDOM)
        && next.name().equalsString(fleetSeed ? "nextLong" : "nextFloat")
        && next.type().equalsString(fleetSeed ? "()J" : "()F");
  }

  // StarSystem has Object.hashCode(). The constellation iterates map.keySet() to create
  // jumps and planet conditions, consuming the shared star RNG before placing its last system.
  // Keep the four systems in creation order. Do not edit the generator or its seeded stream.
  private static final class ArkSystems implements CodeTransform {
    private int allocation, puts, uses;

    @Override
    public void accept(CodeBuilder b, CodeElement e) {
      if (e instanceof NewObjectInstruction n && n.className().asInternalName().equals("java/util/HashMap")) {
        if (allocation != 0) throw new IllegalStateException("Extra Arkgneisis map");
        allocation = 1;
      } else if (allocation == 1 && e instanceof Instruction i && i.opcode() == Opcode.DUP) {
        allocation = 2;
      } else if (allocation == 2 && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESPECIAL
          && i.owner().asInternalName().equals("java/util/HashMap") && i.name().equalsString("<init>")
          && i.type().equalsString("()V")) {
            var ordered = ClassDesc.of("java.util.LinkedHashMap");
            b.invokestatic(HERE, "active", sig("()Z")).ifThenElse(
                yes -> yes.new_(ordered).dup().invokespecial(ordered, "<init>", sig("()V")),
                no -> no.new_(i.owner().asSymbol()).dup().with(i));
            allocation = 3;
          } else {
            if (allocation == 1 || allocation == 2) throw new IllegalStateException("Arkgneisis map constructor");
            if (allocation == 3 && e instanceof InvokeInstruction i) {
              if (i.owner().asInternalName().equals("java/util/Map") && i.name().equalsString("put")) puts++;
              if (i.owner().asInternalName().equals("data/world/LoA_AnarakaadConstellation")
                  && i.name().equalsString("generate")
                  && i.type().equalsString("(Lcom/fs/starfarer/api/campaign/SectorAPI;Ljava/util/Map;)"
                      + "Lcom/fs/starfarer/api/impl/campaign/procgen/Constellation;")
                  && puts == 4)
                uses++;
            }
            b.with(e);
          }
    }

    @Override
    public void atEnd(CodeBuilder b) {
      if (puts != 4 || uses != 1) throw new IllegalStateException("Arkgneisis system order");
    }
  }

  private static boolean intSource(FieldInstruction f) {
    return f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(LAZY) && f.name().equalsString("rng")
        && f.type().equalsString("Ljava/util/Random;");
  }

  private static void verifyBounds(CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int count = 0;
    for (int at = 0; at < ops.size(); at++) {
      if (!(ops.get(at) instanceof FieldInstruction f) || !intSource(f)) continue;
      if (at + 6 >= ops.size() || !(ops.get(at + 1) instanceof LoadInstruction)
          || !(ops.get(at + 2) instanceof LoadInstruction) || ops.get(at + 3).opcode() != Opcode.ISUB
          || ops.get(at + 4).opcode() != Opcode.ICONST_1 || ops.get(at + 5).opcode() != Opcode.IADD
          || !(ops.get(at + 6) instanceof InvokeInstruction i) || i.opcode() != Opcode.INVOKEVIRTUAL
          || !i.owner().asInternalName().equals(RANDOM) || !i.name().equalsString("nextInt")
          || !i.type().equalsString("(I)I"))
        throw new IllegalStateException("Unknown LazyLib integer selection");
      count++;
    }
    if (count != 2) throw new IllegalStateException("Expected two LazyLib inclusive ranges");
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain pd, byte[] input) {
    if (loader == null || name == null) return null;
    try {
      var routed = apply(loader, name, input);
      if (TRACE) {
        var traced = audit(loader, name, routed == null ? input : routed);
        if (traced != null) return traced;
      }
      return routed;
    } catch (RuntimeException | LinkageError error) {
      failure = new IllegalStateException(name, error);
      failure.printStackTrace();
      return null;
    }
  }
}
