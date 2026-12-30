import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName.Gender;
import com.fs.starfarer.api.impl.campaign.events.OfficerManagerEvent.SkillPickPreference;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.lazywizard.lazylib.MathUtils;

public final class WorldFleetCheck extends ClassLoader {
  private static final String ZEA = "org/selkie/zea/";
  private static final String CAPTAINS = ZEA + "fleets/ZeaFleetManager";
  private static final String WEAVER = ZEA + "helpers/ZeaUtils";
  private static final String FLEET = "Lcom/fs/starfarer/api/campaign/CampaignFleetAPI;";
  private static final List<Long> seeds = new ArrayList<>();
  private static final List<Integer> sizes = new ArrayList<>();

  private byte[] route(String name, int draws, int direct, int constructors) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var result = CampaignRandomCalls.apply(this, name, source);
    var cf = ClassFile.of();
    if (result == null || !cf.verify(result).isEmpty() || CampaignRandomCalls.apply(this, name, result) != null)
      throw new AssertionError(name);
    for (var m : cf.parse(result).methods()) if (m.code().isPresent()) {
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
          if (i.name().equalsString("nextSeed")) constructors--;
          if (i.name().equalsString("direct")) direct--;
          if (i.name().equalsString("draw")) draws--;
        }
    }
    if (draws != 0 || direct != 0 || constructors != 0) throw new AssertionError(name);
    return result;
  }

  // Observe the actual boss fleet loop at the boundary with the live fleet factory.
  public static CampaignFleetAPI spawnFleet(long seed, float quality, StarSystemAPI system, String faction, int min,
      int max) {
    if (quality != 0f || min != max || !faction.equals("boss")) throw new AssertionError();
    seeds.add(seed);
    sizes.add(min);
    return null;
  }

  public static void copyFleetMembers(String faction, CampaignFleetAPI from, CampaignFleetAPI to, boolean flag) {
    if (flag || from != null || to == null) throw new AssertionError();
  }

  // Stop at the first operation after the candidate loop. The factory double
  // controls only the returned gender and verifies each RNG draw in sequence.
  private static final RuntimeException finished = new RuntimeException();
  private static int attempts, success;
  private static Random expected;

  public static PersonAPI createOfficer(FactionAPI faction, int level, SkillPickPreference pref, boolean flag,
      CampaignFleetAPI fleet, boolean a, boolean b, int elite, Random random) {
    if (random.nextLong() != expected.nextLong()) throw new AssertionError(attempts);
    attempts++;
    return WorldCheck.stub(PersonAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getGender" -> attempts == success ? Gender.MALE : Gender.FEMALE;
      case "setAICoreId" -> throw finished;
      default -> throw new AssertionError(m);
    });
  }

  private void checkDemeter() throws Exception {
    try (var file = getResourceAsStream("data/scripts/world/SKR_seekerGen.class")) {
      var body = ClassFile.of().parse(file.readAllBytes()).methods().stream()
          .filter(m -> m.methodName().equalsString("spawnDemeter")).findFirst().orElseThrow().code().orElseThrow();
      var calls = new ArrayList<String>();
      for (var op : body) {
        if (op instanceof java.lang.classfile.instruction.FieldInstruction f
            && f.owner().asInternalName().endsWith("/FullName$Gender"))
          calls.add(f.name().stringValue());
        if (op instanceof InvokeInstruction i
            && i.owner().asInternalName().equals("org/magiclib/campaign/MagicCaptainBuilder")
            && (i.name().equalsString("setGender") || i.name().equalsString("create")))
          calls.add(i.name().stringValue());
      }
      if (!calls.equals(List.of("MALE", "setGender", "create"))) throw new AssertionError(calls);
    }
  }

  private void captain(String name, boolean hasFleetFactory) throws Exception {
    var cf = ClassFile.of();
    // An explicitly seeded variant must stay outside the implicit factory rule.
    try (var source = getResourceAsStream(name + ".class")) {
      var rng = ClassDesc.of("java.util.Random");
      var seeded = java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V");
      var explicit = cf.transformClass(cf.parse(source.readAllBytes()),
          ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("createCaptain")
              || m.methodName().equalsString("createFleet"), (b, e) -> {
            if (e instanceof java.lang.classfile.instruction.FieldInstruction f && f.name().equalsString("random"))
              b.new_(rng).dup().ldc(91L).invokespecial(rng, "<init>", seeded);
            else if (e instanceof InvokeInstruction i && i.owner().asSymbol().equals(rng)
                && i.name().equalsString("<init>") && i.type().equalsString("()V"))
              b.ldc(91L).invokespecial(rng, "<init>", seeded);
            else b.with(e);
          }));
      if (!cf.verify(explicit).isEmpty() || CampaignRandomCalls.apply(this, name, explicit) != null)
        throw new AssertionError("explicit captain seed");
    }
    var model = cf.parse(route(name, 0, 2, hasFleetFactory ? 2 : 0));
    if (hasFleetFactory) commanderSources(model);
    var out = cf.transformClass(model,
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("createCaptain"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("createOfficer"))
            b.invokestatic(ClassDesc.of("WorldFleetCheck"), "createOfficer", i.typeSymbol());
          else b.with(e);
        }));
    var type = defineClass(null, out, 0, out.length);
    var method = java.util.Arrays.stream(type.getDeclaredMethods()).filter(m -> m.getName().equals("createCaptain"))
        .findFirst().orElseThrow();
    method.setAccessible(true);
    var key = name + ".createCaptain"
        + java.lang.invoke.MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString()
        + "/direct";
    var old = Misc.random;
    var sector = Global.getSector();
    Global.setSector(WorldCheck.stub(SectorAPI.class, (p, m, args) -> null));
    Misc.random = new Random(87);
    try {
      for (int attempt : List.of(1, 4, 12, 0)) {
        attempts = 0;
        success = attempt;
        expected = attempt == 0 ? new Random(87) : SimulationRandomStream.named(SimulationRandomStream.mix(45L), key);
        if (attempt > 0) CampaignRandom.start(45L);
        try {
          method.invoke(null, true, "alpha_core", null, null, null, Gender.MALE, "independent", null, null, null, 2, 0,
              null, null);
          throw new AssertionError();
        } catch (java.lang.reflect.InvocationTargetException e) {
          if (e.getCause() != finished || attempts != (attempt == 0 ? 11 : Math.min(attempt, 11))) throw e;
        } finally {
          if (attempt > 0) CampaignRandom.finish(null);
        }
      }
    } finally {
      Global.setSector(sector);
      Misc.random = old;
    }
    System.out.println("PASS: " + name + " first candidate, retries, ten-retry limit and inactive source");
  }

  private static void commanderSources(ClassModel magic) {
    var consumers = new ArrayList<String>();
    for (var m : magic.methods()) if (m.code().isPresent()) {
      boolean awaitingCall = false;
      for (var op : m.code().get()) if (op instanceof InvokeInstruction i) {
        if (awaitingCall) {
          if (!i.owner().asInternalName().endsWith("/FleetFactoryV3")) throw new AssertionError(i);
          consumers.add(i.name().stringValue());
        }
        awaitingCall = i.owner().asInternalName().equals("java/util/Random") && i.name().equalsString("<init>")
            && i.type().equalsString("()V");
      }
    }
    if (!consumers.equals(List.of("addCommanderAndOfficersV2", "addCommanderSkills")))
      throw new AssertionError(consumers);
  }

  static void check() throws Exception {
    var loader = new WorldFleetCheck();
    loader.checkDemeter();
    loader.captain("org/magiclib/campaign/MagicCaptainBuilder", false);
    loader.route("org/magiclib/bounty/intel/BountyBoardIntelPlugin", 5, 0, 0);
    loader.captain("data/scripts/util/MagicCampaign", true);
    loader.route("neon/tll/data/scripts/tll_system2", 2, 0, 0);
    commanderSources(ClassFile.of().parse(loader.route("org/magiclib/campaign/MagicFleetBuilder", 0, 0, 2)));
    loader.route(CAPTAINS, 1, 1, 0);
    loader.route(ZEA + "fleets/SpawnElysianHeart", 1, 0, 0);
    loader.route(ZEA + "world/PrepareDarkDeeds", 2, 0, 1);
    var cf = ClassFile.of();
    var out = cf.transformClass(cf.parse(loader.route(WEAVER, 0, 1, 0)),
        ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("ZeaBossGenFleetWeaver"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals(CAPTAINS))
            b.invokestatic(ClassDesc.of("WorldFleetCheck"), i.name().stringValue(), i.typeSymbol());
          else b.with(e);
        }));
    var method = loader.defineClass(null, out, 0, out.length).getMethod("ZeaBossGenFleetWeaver", CampaignFleetAPI.class,
        int.class);
    var owner = WorldCheck.stub(FactionAPI.class, (p, m, args) -> "boss");
    var fleet = WorldCheck.stub(CampaignFleetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getFaction" -> owner;
      case "getStarSystem" -> null;
      default -> throw new AssertionError(m);
    });
    String key = WEAVER + ".ZeaBossGenFleetWeaver(" + FLEET + "I)" + FLEET + "/direct";
    for (long seed : List.of(123456L, 123457L)) {
      var reference = SimulationRandomStream.named(SimulationRandomStream.mix(seed), key);
      seeds.clear();
      sizes.clear();
      MathUtils.getRandom().setSeed(22L);
      CampaignRandom.start(seed);
      try {
        method.invoke(null, fleet, 0);
        if (method.invoke(null, fleet, 389) != fleet) throw new AssertionError("Boss replaced");
      } finally {
        CampaignRandom.finish(null);
      }
      if (!sizes.equals(List.of(180, 180, 29))
          || !seeds.equals(List.of(reference.nextLong(), reference.nextLong(), reference.nextLong())))
        throw new AssertionError(seeds);
      method.invoke(null, fleet, 1);
      if (seeds.getLast() != new Random(22L).nextLong()) throw new AssertionError("LazyLib state");
    }
    System.out.println("PASS: ZEA boss fleet seeds, unchanged 180 FP batches, captain and TT3 draws");
  }
}
