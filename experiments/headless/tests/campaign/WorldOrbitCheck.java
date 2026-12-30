import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipRecoverySpecialData;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.util.*;

final class WorldOrbitCheck extends ClassLoader {
  private static final String APEX = "world/ApexRelicPlacer";
  private static final String NAX = "auxiliagenome/novumagrum/world/systems/nax_koa";
  private static final String SECTOR = "(Lcom/fs/starfarer/api/campaign/SectorAPI;)V";

  private Class<?> route(String name, int direct, int draws) throws Exception {
    byte[] source;
    try (var file = getResourceAsStream(name + ".class")) {
      source = file.readAllBytes();
    }
    var out = CampaignRandomCalls.apply(this, name, source);
    if (direct == 0) {
      if (out != null) throw new AssertionError("Indirect receiver " + name);
      return null;
    }
    var cf = ClassFile.of();
    if (!cf.verify(out).isEmpty() || CampaignRandomCalls.apply(this, name, out) != null) throw new AssertionError(name);
    var model = cf.parse(out);
    if (name.equals(APEX)) {
      var seeded = cf.transformClass(cf.parse(source),
          ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("generate"), new CodeTransform() {
            @Override
            public void atStart(CodeBuilder b) {
              var misc = java.lang.constant.ClassDesc.of(Misc.class.getName());
              var random = java.lang.constant.ClassDesc.of(Random.class.getName());
              b.getstatic(misc, "random", random).lconst_1().invokevirtual(random, "setSeed",
                  java.lang.constant.MethodTypeDesc.ofDescriptor("(J)V"));
            }
            @Override
            public void accept(CodeBuilder b, CodeElement e) {
              b.with(e);
            }
          }));
      if (CampaignRandomCalls.apply(this, name, seeded) != null)
        throw new AssertionError("Explicit Misc.random seed was bypassed");
    }
    for (var m : model.methods()) {
      if (m.code().isEmpty()) continue;
      for (var op : m.code().get())
        if (op instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
          if (i.name().equalsString("direct")) direct--;
          else if (i.name().equalsString("draw")) draws--;
          else throw new AssertionError(i.name());
        }
    }
    if (direct != 0 || draws != 0) throw new AssertionError(name);
    // Activate Apex generation in isolation and use the cache text key as the label.
    if (name.equals(APEX)) out = cf.transformClass(model, ClassTransform.transformingMethodBodies((b, e) -> {
      if (e instanceof FieldInstruction f && f.name().equalsString("GENERATE_RELICS")) b.iconst_1();
      else if (!(e instanceof InvokeInstruction i && i.name().equalsString("text"))) b.with(e);
    }));
    return defineClass(null, out, 0, out.length);
  }

  static void check() throws Exception {
    var loader = new WorldOrbitCheck();
    loader.route("prv/lib/world/prvColchis", 0, 0);
    loader.route("world/drgZarmazd", 2, 1);
    var apex = loader.route(APEX, 6, 0);
    var nax = loader.route(NAX, 2, 8);
    var add = nax.getDeclaredMethod("addDerelict", StarSystemAPI.class, SectorEntityToken.class, String.class,
        ShipCondition.class, float.class, boolean.class);
    add.setAccessible(true);

    var result = new ArrayList<Object>();
    var saved = new HashMap<Object, Object>();
    var memory = WorldCheck.stub(MemoryAPI.class, (p, m, args) -> switch (m.getName()) {
      case "contains" -> saved.containsKey(args[0]);
      case "get" -> saved.get(args[0]);
      case "set" -> saved.put(args[0], args[1]);
      default -> throw new AssertionError(m);
    });
    var wreck = new DerelictShipEntityPlugin() {
      DerelictShipData data;
      @Override
      public DerelictShipData getData() { return data; }
    };
    var spec = WorldCheck.stub(PlanetSpecAPI.class, (p, m, args) -> m.getName().equals("isBlackHole"));
    var star = WorldCheck.stub(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getSpec" -> spec;
      case "isStar" -> true;
      case "getRadius" -> 400f;
      case "getTypeId" -> "star_white";
      case "getStarSystem", "getContainingLocation" -> Global.getSector().getStarSystems().getFirst();
      default -> throw new AssertionError(m);
    });
    var recoveries = new ArrayList<Boolean>();
    var item = WorldCheck.stub(CustomCampaignEntityAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getMemoryWithoutUpdate" -> memory;
      case "getCustomPlugin" -> wreck;
      case "getDetectedRangeMod" -> new StatBonus();
      case "setName", "setFaction", "setDiscoverable", "setSensorProfile" -> null;
      case "setCircularOrbitPointingDown" -> {
        if (args[0] != star || !args[2].equals(400f) || !args[3].equals(30f)) throw new AssertionError(m);
        result.add(args[1]);
        yield null;
      }
      case "setCircularOrbit" -> {
        if (args[0] != star) throw new AssertionError("Orbit focus");
        result.addAll(Arrays.asList(args).subList(1, 4));
        yield null;
      }
      default -> throw new AssertionError(m);
    });
    var entities = new ArrayList<SectorEntityToken>();
    var system = WorldCheck.stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "isProcgen" -> true;
      case "getType" -> StarSystemGenerator.StarSystemType.SINGLE;
      case "getStar" -> star;
      case "getAllEntities" -> entities;
      case "getPlanets" -> List.of(star);
      case "hasBlackHole" -> true;
      case "hasTag" -> false;
      case "addCustomEntity" -> {
        if (args.length == 5 && args[4] instanceof DerelictShipEntityPlugin.DerelictShipData data) {
          wreck.data = data;
          if ("AL_master_Standard".equals(data.ship.variantId)) {
            if (!result.isEmpty()) recoveries.add(saved.get("$salvageSpecialData") instanceof ShipRecoverySpecialData);
            saved.clear();
          }
        }
        yield item;
      }
      default -> throw new AssertionError(m);
    });
    var sector = WorldCheck.stub(SectorAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getStarSystems", "getAllLocations" -> List.of(system);
      case "getEntityById" -> star;
      case "getFaction" -> WorldCheck.stub(FactionAPI.class, (f, method, params) -> "Sample");
      case "getMemoryWithoutUpdate" -> memory;
      default -> throw new AssertionError(m);
    });
    var cargo = WorldCheck.stub(CargoAPI.class, (p, m, args) -> {
      if (m.getName().equals("addWeapons")) result.add(args[1]);
      return null;
    });
    var previous = Global.getFactory();
    var settings = Global.getSettings();
    Global.setSettings(WorldCheck.stub(SettingsAPI.class, (p, method, args) -> {
      if (method.getName().equals("getSpec") && args[0] == SalvageEntityGenDataSpec.class)
        return new SalvageEntityGenDataSpec(new org.json.JSONObject().put("id", args[1]).put("stationRole", "")
            .put("tags", "no_debris").put("type", args[1].equals("wreck") ? "NOT_DISCOVERABLE" : "DISCOVERABLE"));
      return method.invoke(settings, args);
    }));
    Global.setFactory(WorldCheck.stub(FactoryAPI.class, (p, m, args) -> cargo));
    Global.setSector(sector);
    try {
      for (long seed : List.of(123456L, 123457L)) {
        result.clear();
        Misc.random.setSeed(781L);
        StarSystemGenerator.random.setSeed(321L);
        CampaignRandom.start(seed);
        try {
          ((SectorGeneratorPlugin) apex.getConstructor().newInstance()).generate(sector);
          add.invoke(nax.getConstructor().newInstance(), system, star, "kite_Standard", ShipCondition.BATTERED, 500f,
              false);
        } finally {
          CampaignRandom.finish(null);
        }
        var expected = new ArrayList<Object>();
        long phase = SimulationRandomStream.mix(seed);
        var r = SimulationRandomStream.named(phase, APEX + ".generate" + SECTOR + "/direct");
        for (int i = 0; i < 2; i++) expected.addAll(List.of(r.nextFloat() * 360f, 1000f, 50f));
        for (int i = 0; i < 6; i++) {
          expected.addAll(List.of(r.nextFloat() * 360f, 400f * (r.nextFloat() + 1f) * 2.5f, 50f, r.nextInt(3) + 2,
              r.nextInt(3) + 2));
          r.nextInt();
        }
        var orbit = SimulationRandomStream.named(phase, NAX + ".addDerelict"
            + java.lang.invoke.MethodType.methodType(void.class, add.getParameterTypes()).descriptorString() + "/draw");
        float period = 500f / (10f + (float) orbit.nextDouble() * 5f);
        expected.addAll(List.of((float) orbit.nextDouble() * 360f, 500f, period));
        var salvage = new Random(321L);
        for (int i = 0; i < 9; i++) salvage.nextLong();
        if (!expected.equals(result) || Misc.random.nextLong() != new Random(781L).nextLong()
            || StarSystemGenerator.random.nextLong() != salvage.nextLong())
          throw new AssertionError(result);
      }
      var world = new WorldCheck();
      String math = "originem/utils/al/MyMath";
      try (var file = world.getResourceAsStream(math + ".class")) {
        if (CampaignRandomCalls.apply(world, math, file.readAllBytes()) != null) throw new AssertionError(math);
      }
      for (String plugin : List.of("originem.al.ApproLightModPlugin", "data.scripts.ApproLightPlusModPlugin")) {
        var type = world.route(plugin);
        var instance = type.getConstructor().newInstance();
        var master = type.getDeclaredMethod("generateMaster");
        master.setAccessible(true);
        for (long seed : List.of(123456L, 123457L, 0L)) {
          if (seed != 0) CampaignRandom.start(seed);
          else originem.utils.al.MyMath.RANDOM.setSeed(37);
          try {
            Random expected = seed == 0 ? new Random(37) : SimulationRandomStream
                .named(SimulationRandomStream.mix(seed), plugin.replace('.', '/') + ".generateMaster()V/direct");
            for (int j = 0; j < 16; j++) {
              result.clear();
              recoveries.clear();
              master.invoke(instance);
              recoveries.add(Misc.getSalvageSpecial(item) instanceof ShipRecoverySpecialData);
              float offset = expected.nextFloat() * 360f;
              if (result.size() != 3 || recoveries.size() != 3) throw new AssertionError(plugin);
              for (int k = 0; k < 3; k++) {
                float angle = org.lazywizard.lazylib.MathUtils.clampAngle(offset + k * 120f);
                if (!result.get(k).equals(angle) || recoveries.get(k) != expected.nextBoolean())
                  throw new AssertionError(plugin + " " + result + " " + recoveries);
              }
            }
          } finally {
            if (seed != 0) CampaignRandom.finish(null);
          }
        }
      }
      String name = "data.scripts.intel.SexWreckWranglerListener";
      var listener = new WorldCheck().route(name);
      var field = listener.getDeclaredField("VARIANTS_LIST");
      field.setAccessible(true);
      var variants = (String[]) field.get(null);
      var generate = listener.getMethod("generateWreck", SectorEntityToken.class, StarSystemAPI.class);
      var seen = new HashSet<String>();
      long seed = 123456;
      var rolls = stream(seed, generate);
      var angles = stream(seed, Arrays.stream(listener.getDeclaredMethods())
          .filter(m -> m.getName().equals("addDerelict")).findFirst().orElseThrow());
      CampaignRandom.start(seed);
      try {
        for (int i = 0; i < 256; i++) {
          result.clear();
          saved.clear();
          String variant = variants[(int) (rolls.nextDouble() * variants.length)];
          double offset = rolls.nextDouble();
          boolean battered = rolls.nextDouble() < .25;
          boolean recover = rolls.nextDouble() < (battered ? .1 : .25);
          generate.invoke(null, star, system);
          if (!result.equals(
              List.of((float) angles.nextDouble() * 360f, (float) (6500 + 1000 * offset), (float) (200 + 40 * offset)))
              || !variant.equals(wreck.data.ship.variantId)
              || wreck.data.ship.condition != (battered ? ShipCondition.BATTERED : ShipCondition.WRECKED)
              || recover != (Misc.getSalvageSpecial(item) instanceof ShipRecoverySpecialData))
            throw new AssertionError("Wreck " + i + " " + result);
          seen.add(wreck.data.ship.condition + "/" + recover);
        }
        if (seen.size() != 4) throw new AssertionError(seen);
        var report = listener.getMethod("reportEconomyTick", int.class);
        var script = listener.getConstructor(boolean.class).newInstance(false);
        var spawn = stream(seed, report);
        saved.put("$customType", "wreck");
        entities.addAll(Collections.nCopies(80, item));
        result.clear();
        report.invoke(script, 0);
        if (!result.isEmpty()) throw new AssertionError("Wreck cap");
        entities.clear();
        for (int i = 0; i < 16; i++) {
          result.clear();
          report.invoke(script, i);
          if (result.size() != (spawn.nextDouble() < .2 ? 3 : 0)) throw new AssertionError("Spawn " + i);
        }
      } finally {
        CampaignRandom.finish(null);
      }
    } finally {
      Global.setFactory(previous);
      Global.setSettings(settings);
      Global.setSector(null);
    }
    System.out
        .println("PASS: HTE rings, Apex relic and cargo rolls, NAX derelict orbits and independent salvage seeds");
    System.out.println("PASS: Stinger wreck variants, orbits, damage and ship recovery specials");
  }

  private static Random stream(long seed, java.lang.reflect.Method method) {
    return SimulationRandomStream.named(SimulationRandomStream.mix(seed),
        method.getDeclaringClass().getName().replace('.', '/') + "." + method.getName() + java.lang.invoke.MethodType
            .methodType(method.getReturnType(), method.getParameterTypes()).descriptorString() + "/draw");
  }
}
