package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.CampaignRandomCalls;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MemberRefEntry;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static java.util.Map.entry;

/** Route campaign choices in scripts after structural checks. RC10 uses the same runtime. */
public class ModCampaignRandomCalls extends CampaignRandomCalls {
  public ModCampaignRandomCalls(ClassDesc owner) {
    super(owner);
  }

  /** The verified location result and original RNG are both live at this instruction. */
  protected void afterNomadLocations(CodeBuilder b) {}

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
  private static final String RO_HELPER = "roiderUnion/helpers/Helper";
  private static final String RO_MINING = "roiderUnion/fleets/mining/RoiderMiningRouteManager";
  private static final String RO_NOMADS = "roiderUnion/nomads/NomadsHelper";
  private static final String RO_NAMES = "roiderUnion/nomads/NomadsNameKeeper";
  protected static final String STATIONS = "indevo/exploration/stations/DerelictStationPlacer";
  protected static final String ARTILLERY = "indevo/industries/artillery/utils/ArtilleryStationPlacer";
  private static final String FOG = "indevo/exploration/fog/FogWeatherManager";
  private static final String YARDS = "indevo/industries/salvageyards/industry/SalvageYards";
  private static final String PETS = "indevo/industries/petshop/PetLongevity";
  private static final String VAULTS = "data/kaysaar/aotd/vok/plugins/AoTDDataInserter";
  private static final String MAGIC_CAMPAIGN = "data/scripts/util/MagicCampaign";
  private static final Set<String> MAGIC_CAPTAINS =
      Set.of("org/magiclib/campaign/MagicCaptainBuilder", MAGIC_CAMPAIGN);
  private static final String FREEHOLD = "TM_EF/modname/FreeholdBaseSpawner";
  private static final String STARPOCALYPSE = "starpocalypse/helper/CargoUtils";
  private static final String EXECUTIVES = "second_in_command/scripts/ExecutiveOfficerSalvageSpecialGenerator";
  private static final String APPRO_MATH = "originem/utils/al/MyMath";
  private static final String APPRO = "originem/al/ApproLightModPlugin";
  private static final String APPRO_PLUS = "data/scripts/ApproLightPlusModPlugin";
  private static final String CRATES = "kaysaar/uaf/campaign/crates/UAFCratesManager";
  protected static final String THEME = "com/fs/starfarer/api/impl/campaign/procgen/themes/BaseThemeGenerator";
  private static final String OFFICERS = "com/fs/starfarer/api/impl/campaign/events/OfficerManagerEvent";
  private static final String PERSON = "Lcom/fs/starfarer/api/characters/PersonAPI;";
  protected static final String SYSTEM = "Lcom/fs/starfarer/api/campaign/StarSystemAPI;";
  private static final String LORDS = "starlords/controllers/LordController";
  private static final String LORD_UTILS = "starlords/util/Utils";
  private static final String BULTACH = "com/fs/starfarer/api/impl/campaign/bt_DerelictSpawner";
  protected static final String SPECIAL_CACHES = "unthemedweapons/procgen/GenSpecialCaches";
  protected static final String FORTIFIED_CACHES = "unthemedweapons/procgen/GenFortifiedCaches";
  private static final String CACHE_MATH = "unthemedweapons/util/MathUtils";
  private static final String ASH_EVENTS = "ashlib/data/plugins/events/AshlibBaseEventManager";
  private static final String TRADE_DEMAND = "data/kaysaar/aotd/tot/events/AoTDTradeDemandEvent";
  private static final String TRADE = "data/kaysaar/aotd/tot/scripts/trade/route/";
  private static final String CONTRACTS = "data/kaysaar/aotd/tot/scripts/trade/contracts/";
  private static final String CONTRACT = "L" + CONTRACTS + "AoTDTradeContract;";
  private static final String REWARDS = CONTRACTS + "rewards/";
  private static final String MARKET = "Lcom/fs/starfarer/api/campaign/econ/MarketAPI;";
  private static final String ROUTE = "Lcom/fs/starfarer/api/impl/campaign/fleets/RouteManager$RouteData;";
  private static final String FLEET = "Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;";
  protected static final String TOKEN = "Lcom/fs/starfarer/api/campaign/SectorEntityToken;";
  protected static final String SECTOR = "(Lcom/fs/starfarer/api/campaign/SectorAPI;)V";
  private static final Set<String> IMPACT =
      Set.of("<init>(" + FLEET + "Lcom/fs/starfarer/api/fleet/FleetMemberAPI;F)V");
  private static final String GENERATE = "generate" + SECTOR;
  private static final String CONDITION =
      "randomCondition()Lcom/fs/starfarer/api/impl/campaign/rulecmd/salvage/special/"
          + "ShipRecoverySpecial$ShipCondition;";
  private static final Map<String, Set<String>> GENERATORS = Map.ofEntries(entry(EXECUTIVES, Set.of("generate()V")),
      // RogueSynth rolls combat hull modifiers when the fleet interaction opens.
      entry("data/scripts/util/RS_Misc",
          Set.of("rollVariant(FLcom/fs/starfarer/api/combat/ShipAPI$HullSize;Lcom/fs/starfarer/api/fleet/FleetMemberAPI;)Ljava/lang/String;")),
      // The board can create a fleet in shouldShow() while checking personal bounty offers.
      entry("org/magiclib/bounty/intel/BountyBoardIntelPlugin",
          Set.of("advance(F)V", "getCurrMaxPersonalBounties()I")),
      // MagicLib recomputes numAsteroids after super.init. The clock/id seed
      // used later when placing the actual asteroids is explicit.
      entry("org/magiclib/terrain/MagicAsteroidFieldTerrainPlugin",
          Set.of("init(Ljava/lang/String;" + TOKEN + "Ljava/lang/Object;)V")),
      // The collision direction determines the impulse applied to the fleet.
      entry("org/magiclib/terrain/MagicAsteroidImpact", IMPACT),
      entry("data/scripts/terrain/MagicAsteroidImpact", IMPACT),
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
      // VariantsLib rolls elite skills with its own default RNG. The generator passed
      // to the constructor is only used for the officer's level.
      entry("variants_lib/data/OfficerFactoryParams",
          Set.of("<init>(Ljava/lang/String;Ljava/lang/String;Ljava/util/Random;FLjava/lang/String;)V")),
      entry("data/scripts/DRAPE_FleetTransmogrifier", Set.of("reportFleetSpawned(" + FLEET + ")V")),
      entry(FOG, Set.of("<init>()V")),
      entry(ASH_EVENTS, Set.of("getRandom()Ljava/util/Random;")),
      entry(TRADE_DEMAND, Set.of("getRandom()Ljava/util/Random;")),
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
      entry(RO_MINING, Set.of("addRouteFleetIfPossible()V", "getSourceMarket()" + MARKET,
          "pickType()Ljava/lang/String;", "pickFaction(" + MARKET + ")Lcom/fs/starfarer/api/campaign/FactionAPI;",
          "pickDest(" + MARKET + "Ljava/lang/String;)" + SYSTEM)),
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

  private static boolean mod(String name) {
    return name.equals(LAZY) || GENERATORS.containsKey(name) || name.startsWith("org/magiclib/util/")
        || name.startsWith("data/world/") || name.startsWith("data/campaign/") || name.startsWith("data/scripts/world/")
        || name.startsWith("data/scripts/campaign/") || name.startsWith("exerelin/world/")
        || name.startsWith("exerelin/campaign/") || name.startsWith("org/widehorizons/campaign/")
        || name.startsWith("data/scripts/") && name.endsWith("ModPlugin");
  }

  // The bytecode owner can be a campaign subinterface of SectorEntityToken.
  private static boolean order(MemberRefEntry ref) {
    var name = ref.name();
    var type = ref.owner().name();
    if (name.equalsString("addAssignment")) return type.equalsString("com/fs/starfarer/api/campaign/CampaignFleetAPI");
    return (name.equalsString("setCircularOrbit") || name.equalsString("setCircularOrbitWithSpin")
        || name.equalsString("setCircularOrbitPointingDown"))
        && type.stringValue().startsWith("com/fs/starfarer/api/campaign/");
  }

  private static boolean issuesOrders(ClassModel model) {
    for (var e : model.constantPool()) if (e instanceof InterfaceMethodRefEntry i && order(i)) return true;
    return false;
  }

  private static boolean economyListener(ClassModel model) {
    for (var i : model.interfaces())
      if (i.name().equalsString("com/fs/starfarer/api/campaign/listeners/EconomyTickListener")) return true;
    return false;
  }

  // Static fleet factories with one fresh local RNG. A seed written to the inflater is an output.
  private static boolean fleetFactory(MethodModel method) {
    if (!method.methodType().stringValue().endsWith(")" + FLEET) || method.code().isEmpty()
        || !method.flags().has(java.lang.reflect.AccessFlag.STATIC)) return false;
    for (var p : method.methodTypeSymbol().parameterList())
      if (!p.equals(ConstantDescs.CD_String) && (!p.isPrimitive() || p.equals(ConstantDescs.CD_long))) return false;
    var ops = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance).toList();
    int slot = -1;
    for (int j = 0; j < ops.size(); j++) {
      var op = ops.get(j);
      if (hasExplicitSeedOrState(op) || op instanceof FieldInstruction f
          && (f.type().equalsString("Ljava/util/Random;")
              || f.name().equalsString("seed") && f.opcode() != Opcode.PUTFIELD)) return false;
      if (op instanceof StoreInstruction s && s.slot() == slot) return false;
      if (!(op instanceof InvokeInstruction i)) continue;
      if (i.name().equalsString("setSeed") || i.name().equalsString("getSeed")
          || i.type().stringValue().endsWith(")Ljava/util/Random;")) return false;
      if (i.owner().asInternalName().equals(RANDOM) && i.name().equalsString("<init>")) {
        if (slot >= 0 || j + 1 >= ops.size() || !defaultAllocation(ops, j + 1)
            || !(ops.get(j + 1) instanceof StoreInstruction s)) return false;
        slot = s.slot();
        j++;
      }
    }
    return slot >= 0;
  }

  // Limit this to managers passing their own default generator directly to createFleet.
  // Assignments and patrol sizes in the same method keep using that same object.
  private static boolean sourceFleet(MethodModel method) {
    if (!method.methodName().equalsString("spawnFleet") || !method.methodType().equalsString("()" + FLEET)
        || method.flags().has(java.lang.reflect.AccessFlag.STATIC) || method.code().isEmpty())
      return false;
    String fleets = "com/fs/starfarer/api/impl/campaign/fleets/", params = fleets + "FleetParamsV3";
    var ops = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance).toList();
    int random = -1, local = -1;
    boolean size = false, bound = false;
    for (int j = 0; j < ops.size(); j++) {
      var op = ops.get(j);
      if (op instanceof StoreInstruction s && (s.slot() == random || s.slot() == local)
          || op instanceof TypeCheckInstruction c && c.type().asInternalName().equals(RANDOM)
          || op instanceof FieldInstruction f && (f.name().equalsString("seed") && f.opcode() != Opcode.PUTFIELD
              || f.opcode() == Opcode.PUTFIELD && f.type().equalsString("Ljava/lang/Object;") && j > 0
                  && ops.get(j - 1) instanceof LoadInstruction r && r.slot() == random))
        return false;
      if (op instanceof InvokeInstruction i) {
        String owner = i.owner().asInternalName();
        if (owner.equals(RANDOM) && i.name().equalsString("<init>")) {
          if (random >= 0 || j + 1 >= ops.size() || !defaultAllocation(ops, j + 1)
              || !(ops.get(j + 1) instanceof StoreInstruction s))
            return false;
          random = s.slot();
          j++;
        } else if (owner.equals(RANDOM) && i.name().equalsString("nextInt") && i.type().equalsString("(I)I")) {
          size = random >= 0;
        } else if (owner.equals(params) && i.name().equalsString("<init>")) {
          if (!size || local >= 0 || j + 1 >= ops.size() || !(ops.get(j + 1) instanceof StoreInstruction s)
              || s.slot() == random)
            return false;
          local = s.slot();
          j++;
        } else if (i.name().equalsString("setSeed") || i.name().equalsString("getSeed")
            || i.type().stringValue().endsWith(")Ljava/util/Random;"))
          return false;
      }
      if (op instanceof FieldInstruction f && f.type().equalsString("Ljava/util/Random;")) {
        if (bound || local < 0 || j + 2 >= ops.size() || f.opcode() != Opcode.PUTFIELD
            || !f.owner().asInternalName().equals(params) || !f.name().equalsString("random")
            || !(ops.get(j - 2) instanceof LoadInstruction p) || p.slot() != local
            || !(ops.get(j - 1) instanceof LoadInstruction r) || r.slot() != random
            || !(ops.get(j + 1) instanceof LoadInstruction arg) || arg.slot() != local
            || !(ops.get(j + 2) instanceof InvokeInstruction call) || call.opcode() != Opcode.INVOKESTATIC
            || !call.owner().asInternalName().equals(fleets + "FleetFactoryV3")
            || !call.name().equalsString("createFleet") || !call.type().equalsString("(L" + params + ";)" + FLEET))
          return false;
        bound = true;
      } else if (hasExplicitSeedOrState(op)) return false;
    }
    return bound;
  }

  private boolean campaignConstructor(CodeBuilder b, String key, InvokeInstruction i) {
    if (i.opcode() != Opcode.INVOKESPECIAL || !i.owner().asInternalName().equals(RANDOM)
        || !i.name().equalsString("<init>") || !i.type().equalsString("()V")) return false;
    // The initial economy and fleet advances run during generation too. Keep reloads separate.
    b.invokestatic(runtime, "generating", sig("()Z")).invokestatic(runtime, "simulating", sig("()Z")).ior();
    seedConstructor(b, key, i);
    return true;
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

  private boolean defaultFreeholdSource(ClassModel model) {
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

  // Both event sources lose their transient generator on reload. Seed only the null fallback,
  // leaving supplied Random instances, explicit seeds and overrides in charge of their own state.
  private static boolean eventSource(ClassModel model, CodeModel body) {
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    if (ops.size() != 11 || !body.exceptionHandlers().isEmpty() || ops.get(0).opcode() != Opcode.ALOAD_0
        || !(ops.get(2) instanceof BranchInstruction test) || test.opcode() != Opcode.IFNONNULL
        || !(body instanceof java.lang.classfile.attribute.CodeAttribute code)
        || code.labelToBci(test.target()) != ops.stream().limit(8).mapToInt(Instruction::sizeInBytes).sum()
        || ops.get(3).opcode() != Opcode.ALOAD_0 || !defaultAllocation(ops, 7)
        || ops.get(8).opcode() != Opcode.ALOAD_0 || ops.get(10).opcode() != Opcode.ARETURN) return false;
    for (int at : new int[]{1, 7, 9}) {
      if (!(ops.get(at) instanceof FieldInstruction f) || f.opcode() != (at == 7 ? Opcode.PUTFIELD : Opcode.GETFIELD)
          || !f.owner().asSymbol().equals(model.thisClass().asSymbol()) || !f.name().equalsString("random")
          || !f.type().equalsString("Ljava/util/Random;")) return false;
    }
    return model.fields().stream().anyMatch(f -> f.fieldName().equalsString("random")
        && f.fieldType().equalsString("Ljava/util/Random;") && f.flags().has(java.lang.reflect.AccessFlag.TRANSIENT));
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

  @Override
  protected boolean directSource(String caller, FieldInstruction field) {
    if (super.directSource(caller, field)) return true;
    String holder = field.owner().asInternalName();
    return field.opcode() == Opcode.GETSTATIC && field.type().equalsString("Ljava/util/Random;")
        && (caller.equals("originem/al/scripts/world/systems/Agustin") && holder.equals(APPRO_MATH)
            && field.name().equalsString("RANDOM") || holder.equals(LAZY) && field.name().equalsString("rng"));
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
      boolean commander = method.equals("createFleet") && desc.endsWith(")" + FLEET)
          && (owner.equals("org/magiclib/campaign/MagicFleetBuilder") && m.methodTypeSymbol().parameterCount() == 21
              || owner.equals(MAGIC_CAMPAIGN) && m.methodTypeSymbol().parameterCount() == 19);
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
      if (body.elementStream().anyMatch(ModCampaignRandomCalls::hasExplicitSeedOrState)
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

  private void bindRoider(CodeBuilder b, String key) {
    b.ldc(key + "/direct").invokestatic(runtime, "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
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
        if (method.equals("addRouteFleetIfPossible")) {
          if (ops.get(at + 1) instanceof InvokeInstruction draw && draw.owner().asInternalName().equals(RANDOM)
              && draw.name().equalsString("nextLong") && draw.type().equalsString("()J")
              && ops.get(at + 7) instanceof InvokeInstruction route && route.name().equalsString("addRoute")
              && route.owner().asInternalName().equals("com/fs/starfarer/api/impl/campaign/fleets/RouteManager"))
            uses++;
        } else if (method.equals("getSourceMarket") || method.equals("pickDest")) {
          if (ops.get(at - 2) instanceof LoadInstruction list && ops.get(at + 1) instanceof LoadInstruction bound
              && list.slot() == bound.slot() && ops.get(at + 2) instanceof InvokeInstruction size
              && size.owner().asInternalName().equals("java/util/List") && size.name().equalsString("size")
              && ops.get(at + 3) instanceof InvokeInstruction draw && draw.owner().asInternalName().equals(RANDOM)
              && draw.name().equalsString("nextInt") && draw.type().equalsString("(I)I")
              && ops.get(at + 4) instanceof InvokeInstruction get && get.name().equalsString("get")
              && get.owner().asInternalName().equals("java/util/List")) uses++;
        } else if (method.equals("hasOrganics") || method.equals("hasRareOre") || method.equals("hasVolatiles")) {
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
  private byte[] startingDamage(ClassFile cf, ClassModel model) {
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
          b.invokestatic(runtime, "generating", sig("()Z")).ldc("player fleet").aload(0)
              .invokevirtual(ClassDesc.of("java.lang.String"), "equals", sig("(Ljava/lang/Object;)Z")).iand();
          seedConstructor(b, key, (InvokeInstruction) e);
        } else b.with(e);
      }
    }));
  }

  // Replace only the wall-clock default. Reuse the result of the mod's own memory test.
  private byte[] fleetClock(ClassLoader loader, String name, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    String desc = "(" + FLEET + ")V";
    var ctor = model.methods().stream().filter(m -> m.methodName().equalsString("<init>")
        && m.methodType().equalsString(desc)).findFirst().orElseThrow();
    var body = ctor.code().orElseThrow();
    if (routed(body)) return null;
    var ops = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    int test = -1;
    boolean clock = false;
    for (int j = 1; j + 1 < ops.size(); j++) {
      if (!(ops.get(j) instanceof InvokeInstruction i)) continue;
      if (i.opcode() == Opcode.INVOKESTATIC && i.owner().asInternalName().equals("java/lang/System")
          && i.name().equalsString("currentTimeMillis") && ops.get(j + 1) instanceof FieldInstruction f
          && f.opcode() == Opcode.PUTFIELD && f.name().equalsString("seed") && f.type().equalsString("J")
          && f.owner().asInternalName().equals(name)) clock = true;
      if (clock && ops.get(j - 1) instanceof ConstantInstruction k && "$salvageSeed".equals(k.constantValue())
          && i.owner().asInternalName().equals("com/fs/starfarer/api/campaign/rules/MemoryAPI")
          && i.name().equalsString("contains") && i.type().equalsString("(Ljava/lang/String;)Z")
          && ops.get(j + 1).opcode() == Opcode.IFEQ) {
        if (test >= 0) throw new IllegalStateException("Duplicate fleet seed test");
        test = j;
      }
    }
    if (test < 0) throw new IllegalStateException("Unknown VariantsLib fleet seed");
    int at = test;
    return cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == ctor, new CodeTransform() {
      int pos;
      public void accept(CodeBuilder b, CodeElement e) {
        b.with(e);
        if (e instanceof Instruction && pos++ == at)
          b.dup().ifThen(Opcode.IFEQ, absent -> absent.invokestatic(runtime, "active", sig("()Z"))
              .ifThen(owner -> owner.aload(0).ldc(name + ".<init>" + desc + "/clock")
                  .invokestatic(runtime, "nextSeed", sig("(Ljava/lang/String;)J"))
                  .putfield(model.thisClass().asSymbol(), "seed", ConstantDescs.CD_long)));
      }
    }));
  }

  @Override
  protected byte[] rewrite(ClassLoader loader, String name, byte[] input) {
    // A named generator in the game's package still requires its narrower method selection.
    if (eligible(name) && !GENERATORS.containsKey(name)) return super.rewrite(loader, name, input);
    if (name.equals("variants_lib/data/VariantsLibFleetParams")) return fleetClock(loader, name, input);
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
    boolean known = mod(name);
    boolean world = name.startsWith("world/") || name.contains("/world/") || name.contains("/procgen/");
    boolean discover = !name.contains("$") && (world || name.startsWith("data/") || name.endsWith("Plugin")
        || name.contains("/scripts/") || name.contains("/campaign/") || name.contains("/systems/"));
    // Inspect only the declared interfaces and direct parent, without loading a class.
    var model = ClassFile.of().parse(input);
    boolean script = !name.startsWith("com/fs/starfarer/");
    boolean economy = script && economyListener(model);
    String parent = script ? model.superclass().map(t -> t.asInternalName()).orElse("") : "";
    boolean terrain = parent.startsWith("com/fs/starfarer/api/impl/campaign/terrain/");
    boolean manager = parent.equals("com/fs/starfarer/api/impl/campaign/fleets/SourceBasedFleetManager");
    if (!known && !discover && !script) return null;
    if (name.equals(FREEHOLD) && !defaultFreeholdSource(model)) return null;
    boolean master = name.equals(APPRO) || name.equals(APPRO_PLUS);
    if (!master && !name.equals(EXECUTIVES) && !name.equals(ARK) && !name.equals(RO_NAMES) && !name.equals(RO_NOMADS)
        && !name.equals(RO_RESOURCES) && !name.startsWith(DEPTHS) && !hasCalls(model))
      return null;
    var target = known ? GENERATORS.get(name) : discover ? generationMethods(model, world) : null;
    boolean unclaimed = !known && target == null && !economy;
    var factories =
        unclaimed && script && (manager || discover || terrain)
            ? model.methods().stream()
                .filter(m -> manager && sourceFleet(m) || (discover || terrain) && fleetFactory(m)).toList()
            : List.of();
    boolean orders = unclaimed && factories.isEmpty() && !terrain;
    if (orders && (!script || !issuesOrders(model))) return null;
    var cf = ScriptHierarchy.reader(loader);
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
            b.dup().invokestatic(runtime, "nebulaDefault", sig("(Ljava/util/Random;)V"));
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
      boolean listener = economy
          && (signature.equals("reportEconomyMonthEnd()V") || signature.equals("reportEconomyTick(I)V"));
      boolean managed = listener && body.elementStream().anyMatch(ModCampaignRandomCalls::hasExplicitSeedOrState);
      boolean constructorOnly = listener && !managed || factories.contains(owner);
      boolean ambient = terrain && !selected && signature.equals("applyEffect(" + TOKEN + "F)V")
          || orders && body.elementStream().anyMatch(
              e -> e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE && order(i.method()));
      if (method.equals("<clinit>") || !selected && !constructorOnly && !ambient || routed(body)
          || selected && (name.equals(ASH_EVENTS) || name.equals(TRADE_DEMAND)) && !eventSource(model, body)
          || (name.equals(FOG) || name.equals(YARDS)) && !defaultFieldSource(name, body)) {
        mb.with(element);
        return;
      }
      String key = name + "." + signature;
      if (managed || ambient) {
        // Keep the mod's Random objects intact, including a no-arg constructor followed by setSeed.
        // Existing package rules still own unrelated Math.random() and Collections.shuffle(list).
        // Terrain and movement outside those packages use only the ambient Math.random() calls.
        mb.transformCode(body, (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && (!ambient || i.owner().asInternalName().equals("java/lang/Math")) && route(b, name, method, key, i))
            changed[0] = true;
          else b.with(e);
        });
        return;
      }
      if (!selected) {
        // Outside a known route, select only Random().
        mb.transformCode(body, (b, e) -> {
          if (e instanceof InvokeInstruction i && campaignConstructor(b, key, i)) changed[0] = true;
          else b.with(e);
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
                .invokestatic(runtime, "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"))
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
          if (e instanceof FieldInstruction f && freeholdField(f)) b.ldc(FREEHOLD + ".random/direct").invokestatic(runtime,
              "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      // The browser seeds its private Random(long) from Misc.random.nextLong().
      // Route only the ambient source, including the four reward draws. Keep
      // the private RNG, all explicit arguments, shuffle order and flavour UI.
      if (name.startsWith(CONTRACTS) && target != null && GENERATORS.containsKey(name)) {
        if (body.elementStream().filter(e -> e instanceof FieldInstruction f && miscRandom(f)).count() != 1)
          throw new IllegalStateException("Changed contract random source " + key);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) b.ldc(key + "/direct").invokestatic(runtime, "direct",
              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      if (name.equals(SPECIAL_CACHES) || name.equals(FORTIFIED_CACHES) || name.equals(CACHE_MATH)) {
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) {
            b.invokestatic(runtime, "generating", sig("()Z")).ifThen(yes -> yes.ldc(key + "/direct").invokestatic(runtime,
                "direct", sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;")));
            changed[0] = true;
          }
        });
        return;
      }
      if (name.equals(PETS) || name.equals(VAULTS)
          && (method.equals("assignGenericFacilities") || method.equals("getMegastructureSystems"))) {
        verifyListChoices(body, method);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof FieldInstruction f && miscRandom(f)) b.ldc(key + "/direct").invokestatic(runtime, "direct",
              sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
        });
        changed[0] = true;
        return;
      }
      if (name.equals(RO_NAMES) || name.equals(RO_NOMADS) || name.equals(RO_RESOURCES) || name.equals(RO_MINING)) {
        verifyRoiderUses(body, method);
        mb.transformCode(body, (b, e) -> {
          b.with(e);
          if (e instanceof InvokeInstruction i && roiderSource(i)) {
            // The route still owns the seed passed to addRoute.
            if (name.equals(RO_MINING))
              b.invokestatic(runtime, "simulating", sig("()Z")).ifThen(sim -> bindRoider(sim, key));
            else bindRoider(b, key);
          }
          if (name.equals(RO_NOMADS) && e instanceof InvokeInstruction i && roiderLocations(i)) afterNomadLocations(b);
        });
        changed[0] = true;
        return;
      }
      boolean nebula =
          name.equals(NEBULA) && (method.equals("genplanetarynebulas") && owner.methodType().equalsString(SECTOR)
              || method.equals("addSystemwideNebula")
                  && owner.methodType().equalsString("(" + SYSTEM + "FLjava/lang/String;)V"));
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
      mb.transformCode(body, new Choices(name, method, key, changed) {
        boolean defaultRandom;

        @Override
        protected String direct(InvokeInstruction call) {
          if (nebula && previous instanceof FieldInstruction f && nebulaField(f) && f.opcode() == Opcode.GETSTATIC
              && call.opcode() == Opcode.INVOKEVIRTUAL && call.owner().asInternalName().equals(RANDOM)
              && call.name().equalsString("nextFloat") && call.type().equalsString("()F")) return "nebula";
          if (super.direct(call) != null || previous instanceof FieldInstruction f
              && MAGIC_CAPTAINS.contains(name) && method.equals("createCaptain") && officer(f, call)
              || lazyDraws && previous instanceof InvokeInstruction getter && lazyDraw(getter, call, name.equals(WEAVER))
              || name.equals(BULTACH) && previous instanceof InvokeInstruction source && lazySource(source)
                  && call.opcode() == Opcode.INVOKESTATIC && call.owner().asInternalName().equals("java/util/Collections")
                  && call.name().equalsString("shuffle") && call.type().equalsString("(Ljava/util/List;Ljava/util/Random;)V"))
            return floating ? "lazy" : "direct";
          return null;
        }

        @Override
        protected boolean replace(CodeBuilder b, InvokeInstruction call) {
          boolean implicit = defaultRandom;
          defaultRandom = false;
          if (listener && campaignConstructor(b, key, call)) return true;
          return kotlin && collection(b, key, call, implicit, name.equals(RAT_EXTENSIONS)) || super.replace(b, call);
        }

        @Override
        public void accept(CodeBuilder b, CodeElement e) {
          if (e instanceof FieldInstruction f && ((crates || threat) && miscRandom(f)
              || name.equals(LORDS) && f.opcode() == Opcode.GETSTATIC && lordSource(f))) {
            b.with(f).ldc(key + "/direct").invokestatic(runtime, "direct",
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
            b.with(f).ldc(key + "/direct").invokestatic(runtime, "lazy",
                sig("(Ljava/util/Random;Ljava/lang/String;)Ljava/util/Random;"));
            changed[0] = true;
            return;
          }
          if (!(e instanceof InvokeInstruction))
            defaultRandom = kotlin && previous instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC
                && f.owner().asInternalName().equals("kotlin/random/Random") && f.name().equalsString("Default")
                && f.type().equalsString("Lkotlin/random/Random$Default;") && e instanceof TypeCheckInstruction cast
                && cast.opcode() == Opcode.CHECKCAST && cast.type().asInternalName().equals("kotlin/random/Random");
          super.accept(b, e);
        }
      });
    }));
    return changed[0] ? out : null;
  }

  private static boolean nebulaField(FieldInstruction f) {
    return f.owner().asInternalName().equals(NEBULA) && f.name().equalsString("random")
        && f.type().equalsString("Ljava/util/Random;");
  }

  // Keep Kotlin's null, empty and bounds behavior. The installed shuffled overload
  // copies the input and calls Collections.shuffle; random/randomOrNull use nextInt(size).
  private boolean collection(CodeBuilder b, String key, InvokeInstruction i, boolean implicit,
      boolean generationOnly) {
    if (i.opcode() != Opcode.INVOKESTATIC || !i.owner().asInternalName().equals("kotlin/collections/CollectionsKt"))
      return false;
    if (i.name().equalsString("shuffled") && i.type().equalsString("(Ljava/lang/Iterable;)Ljava/util/List;")) {
      b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(
          yes -> yes.ldc(key + "/shuffled")
              .invokestatic(runtime, "collectionSource", sig("(Ljava/lang/String;)Ljava/util/Random;"))
              .invokestatic(i.owner().asSymbol(), "shuffled", i.typeSymbol().insertParameterTypes(1, RNG)),
          no -> no.with(i));
      return true;
    }
    if (implicit && (i.name().equalsString("random") || i.name().equalsString("randomOrNull"))
        && i.type().equalsString("(Ljava/util/Collection;Lkotlin/random/Random;)Ljava/lang/Object;")) {
      b.invokestatic(runtime, generationOnly ? "generating" : "active", sig("()Z"))
          .ifThen(yes -> yes.pop().ldc(key + "/choice")
              .invokestatic(runtime, "collectionSource", sig("(Ljava/lang/String;)Ljava/util/Random;"))
              .invokestatic(ClassDesc.of("kotlin.random.PlatformRandomKt"), "asKotlinRandom",
                  sig("(Ljava/util/Random;)Lkotlin/random/Random;")))
          .with(i);
      return true;
    }
    return false;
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
  private final class ArkSystems implements CodeTransform {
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
            b.invokestatic(runtime, "active", sig("()Z")).ifThenElse(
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
}
