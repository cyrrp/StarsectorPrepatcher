import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.PlanetSpecAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorGeneratorPlugin;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.util.Misc;
import java.lang.classfile.ClassFile;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import org.lwjgl.util.vector.Vector2f;

public final class WorldCheck extends ClassLoader {
  private static void require(boolean value) {
    if (!value) throw new AssertionError();
  }

  Class<?> route(String name) throws Exception {
    var local = name.replace('.', '/');
    byte[] source;
    try (var file = getResourceAsStream(local + ".class")) {
      source = file.readAllBytes();
    }
    byte[] out = CampaignRandomCalls.apply(this, local, source);
    require(out != null);
    var cf = ClassFile.of();
    require(cf.verify(out).isEmpty());
    int constructors = switch (name) {
      case "data.scripts.US_modPlugin" -> 26;
      case "data.scripts.util.US_utils" -> 6;
      case "data.scripts.util.US_hyceanManager" -> 1;
      default -> 0;
    };
    if (constructors != 0) {
      for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var e : m.code().get())
        if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
          if (i.name().equalsString("nextSeed")) constructors--;
          else require(i.name().equalsString("active"));
        }
      require(constructors == 0);
    }
    if (name.endsWith(".NAGen")) {
      int calls = 0, defaults = 0;
      for (var m : cf.parse(out).methods()) if (m.code().isPresent()) for (var e : m.code().get())
        if (e instanceof InvokeInstruction i && i.owner().asInternalName().equals("CampaignRandom")) {
          if (i.name().equalsString("nebulaDefault")) defaults++;
          if (i.name().equalsString("nebula")) calls++;
        }
      require(calls == 10 && defaults == 1);
    }
    if (name.endsWith("PrepareAbyss")) {
      int calls = 0;
      for (var m : cf.parse(out).methods()) {
        if (!m.methodName().equalsString("GenerateUnderworld")) continue;
        for (var e : m.code().orElseThrow()) if (e instanceof InvokeInstruction i
            && i.owner().asInternalName().equals("CampaignRandom") && i.name().equalsString("direct"))
          calls++;
      }
      require(calls == 5);
    }
    if (name.endsWith("ASF_arkTechSpawnPlugin")) {
      var calls = new ArrayList<String>();
      for (var m : cf.parse(out).methods()) {
        for (var e : m.code().orElseThrow()) if (e instanceof InvokeInstruction i) {
          if (i.owner().asInternalName().equals("CampaignRandom")) {
            require(m.methodName().equalsString("spawnArkTech"));
            calls.add(i.name().stringValue());
          } else if (m.methodName().equalsString("spawnArkTech")) {
            if (i.owner().asInternalName().equals("java/util/Random"))
              calls.add(i.name().stringValue() + i.type().stringValue());
            if (i.name().equalsString("getLocations") && i.type().stringValue().startsWith("(Ljava/util/Random;"))
              calls.add("locations");
          }
        }
      }
      require(calls.equals(List.of("active", "nextSeed", "<init>(J)V", "<init>()V", "locations")));
    }
    if (name.endsWith("goat_Taivassija")) {
      int calls = 0;
      for (var m : cf.parse(out).methods()) {
        if (!m.methodName().equalsString("generate")) continue;
        for (var e : m.code().orElseThrow()) if (e instanceof InvokeInstruction i
            && i.owner().asInternalName().equals("CampaignRandom") && i.name().equalsString("draw"))
          calls++;
      }
      require(calls == 12);
      return null;
    }
    var type = defineClass(name, out, 0, out.length);
    var transformer = new CampaignRandomCalls();
    require(Arrays.equals(out, transformer.transform(this, local, type, null, source)));
    require(transformer.transform(this, local, type, null, out) == null);
    CampaignRandomCalls.check();
    return type;
  }

  static <T> T stub(Class<T> type, java.lang.reflect.InvocationHandler body) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, body));
  }

  private Class<?> original(String name) throws Exception {
    try (var file = getResourceAsStream(name.replace('.', '/') + ".class")) {
      byte[] source = file.readAllBytes();
      return defineClass(name, source, 0, source.length);
    }
  }

  private static void weighted() throws Exception {
    var loader = new WorldCheck();
    var type = loader.route("com.fs.starfarer.api.util.WeightedRandomPicker");
    var edens = loader.original("data.TA.systems.EdensPromiseKt").getMethod("getRandomLocation");
    var pick = type.getMethod("pick");
    var invoke = type.getMethod("pick", Random.class);
    var add = type.getMethod("add", Object.class);
    var highest = type.getMethod("getItemWithHighestWeight");
    String base = "com/fs/starfarer/api/util/WeightedRandomPicker.pick()Ljava/lang/Object;/draw@";
    long seed = 123456L;
    var ref = SimulationRandomStream.named(SimulationRandomStream.mix(seed),
        base + "data.TA.systems.EdensPromiseKt.getRandomLocation");
    var table = Files.createTempFile("weighted-", ".tsv");
    try {
      CampaignRandom.start(seed);
      try {
        for (boolean unweighted : List.of(false, true)) {
          var picker = type.getConstructor(boolean.class).newInstance(unweighted);
          require(pick.invoke(picker) == null);
          for (int i = 0; i < 9; i++) add.invoke(picker, i);
          var supplied = new Random(11L);
          var expected = new Random(11L);
          type.getMethod("setRandom", Random.class).invoke(picker, supplied);
          for (int i = 0; i < 16; i++) {
            int index = unweighted ? (int) (9 * expected.nextDouble()) : (int) (9 * expected.nextFloat());
            require((int) pick.invoke(picker) == index);
            var other = new Random(i);
            var alt = new Random(i);
            index = unweighted ? (int) (9 * alt.nextDouble()) : (int) (9 * alt.nextFloat());
            require((int) invoke.invoke(picker, other) == index && other.nextLong() == alt.nextLong());
            require(type.getMethod("getRandom").invoke(picker) == supplied);
            // RC10 breaks ties with a new implicit picker, even on a seeded instance.
            require(highest.invoke(picker) != null);
            var points = new ArrayList<>(
                List.of(31000f, 12000f, -18000f, 5000f, -7800f, 22000f, -28000f, 9000f, -12000f, -38000f, -7000f));
            float x = points.remove((int) (float) (ref.nextDouble() * points.size()));
            float y = points.remove((int) (float) (ref.nextDouble() * points.size()));
            require(edens.invoke(null).equals(new Vector2f(x, y)));
          }
          require(supplied.nextLong() == expected.nextLong());
          type.getMethod("setRandom", Random.class).invoke(picker, new Object[]{null});
          java.util.concurrent.Callable<Object> viaLambda = () -> pick.invoke(picker);
          require(viaLambda.call() != null);
        }
      } finally {
        CampaignRandom.finish(table);
      }
      var rows = Files.readString(table);
      require(rows.contains(base + "WorldCheck.weighted\t64\t"));
      require(rows.contains(base + "WorldCheck.lambda$weighted$"));
      require(!rows.contains("/0x") && !rows.contains("@com.fs.starfarer.api.util.WeightedRandomPicker"));
    } finally {
      Files.deleteIfExists(table);
    }
    System.out.println("PASS: Eulogio placement, weighted, equal and explicit choices, wrapper and lambda keys");
  }

  private static void gameSeeds() throws Exception {
    var loader = new WorldCheck();
    var misc = loader.route("com.fs.starfarer.api.util.Misc");
    var generator = misc.getMethod("genRandomSeed");
    var field = misc.getDeclaredField("seedUniquifier");
    field.setAccessible(true);
    var counter = (java.util.concurrent.atomic.AtomicLong) field.get(null);
    String manager = "com.fs.starfarer.api.impl.campaign.ghosts.SensorGhostManager";
    String internal = manager.replace('.', '/');
    byte[] source;
    try (var file = loader.getResourceAsStream(internal + ".class")) {
      source = file.readAllBytes();
    }
    var routed = CampaignRandomCalls.apply(loader, internal, source);
    if (routed != null) source = routed;
    for (var method : ClassFile.of().parse(source).methods())
      if (method.code().isPresent()) for (var op : method.code().get()) if (op instanceof InvokeInstruction i)
        require(!i.owner().asInternalName().equals("CampaignRandom") || !i.name().equalsString("gameSeed"));
    var ghosts = loader.defineClass(manager, source, 0, source.length);
    var random = ghosts.getDeclaredField("random");
    random.setAccessible(true);
    var outside = (java.util.concurrent.Callable<Boolean>) () -> {
      long before = counter.get();
      long start = System.nanoTime();
      long raw = (long) generator.invoke(null);
      long finish = System.nanoTime();
      long stamp = raw ^ counter.get();
      return before * 181783497276652981L == counter.get() && start <= stamp && stamp <= finish;
    };
    require(outside.call());
    CampaignRandom.start(123456L);
    try {
      var seeds = SimulationRandomStream.named(SimulationRandomStream.mix(123456L),
          "Misc.genRandomSeed@" + manager + ".<init>");
      for (int i = 0; i < 2; i++) {
        var task = new java.util.concurrent.FutureTask<>(outside);
        new Thread(task).start();
        require(task.get());
        generator.invoke(null);
        long before = counter.get();
        var object = ghosts.getConstructor().newInstance();
        require(before * 181783497276652981L == counter.get());
        require(((Random) random.get(object)).nextLong() == new Random(seeds.nextLong()).nextLong());
      }
    } finally {
      CampaignRandom.finish(null);
    }
    require(outside.call());
    System.out
        .println("PASS: one Misc seed per SensorGhostManager, original RC10 timestamp off owner and after finish");
  }

  // Let the real script show its dialog once. Exercise the constructor chain and
  // nextInterval after setRandom separately so an explicit RNG cannot be replaced.
  private static void trucking() throws Exception {
    var loader = new WorldCheck();
    var interval = loader.route("com.fs.starfarer.api.util.IntervalUtil");
    loader.original("ConfigMenu.ConfigScript$ModState");
    var config = loader.original("ConfigMenu.ConfigScript");
    var create = interval.getConstructor(float.class, float.class);
    var next = interval.getMethod("nextInterval");
    var duration = interval.getMethod("getIntervalDuration");
    String key = "com/fs/starfarer/api/util/IntervalUtil.nextInterval()V/draw@ConfigMenu.ConfigScript.<init>";
    for (long seed : List.of(123456L, 123457L)) for (int extra : List.of(0, 27)) {
      boolean[] initial = {true};
      int[] shown = {0};
      var memory = stub(MemoryAPI.class, (p, method, args) -> {
        require(args[0].equals("$ST_Initial_Config"));
        if (method.getName().equals("getBoolean")) return initial[0];
        require(method.getName().equals("set") && args[1].equals(false));
        initial[0] = false;
        return null;
      });
      var ui = stub(CampaignUIAPI.class, (p, method, args) -> {
        require(method.getName().equals("showInteractionDialog"));
        require(args[0].getClass().getName().equals("ConfigMenu.ConfigIDP") && args[1] == null);
        shown[0]++;
        return true;
      });
      Global.setSector(stub(SectorAPI.class, (p, method, args) -> switch (method.getName()) {
        case "getMemory" -> memory;
        case "getCampaignUI" -> ui;
        default -> throw new AssertionError(method);
      }));
      CampaignRandom.start(seed);
      try {
        for (int i = 0; i < extra; i++) create.newInstance(.1f, .2f);
        var script = (EveryFrameScript) config.getConstructor().newInstance();
        var ref = SimulationRandomStream.named(SimulationRandomStream.mix(seed), key);
        float delay = .1f + .1f * (float) ref.nextDouble();
        var field = config.getDeclaredField("interval");
        field.setAccessible(true);
        require((float) duration.invoke(field.get(script)) == delay);
        float elapsed = 0;
        for (int tick = 0; tick < 15; tick++) {
          script.advance(1f / 60f);
          elapsed += 1f / 60f;
          require(shown[0] == (elapsed >= delay ? 1 : 0));
        }
        require(script.isDone() && !initial[0]);
        var timer = create.newInstance(.1f, .2f);
        var supplied = new Random(9L);
        var expected = new Random(9L);
        interval.getMethod("setRandom", Random.class).invoke(timer, supplied);
        next.invoke(timer);
        require((float) duration.invoke(timer) == .1f + .1f * expected.nextFloat());
        interval.getMethod("randomize").invoke(timer);
        require((float) interval.getMethod("getElapsed").invoke(timer) == .1f * expected.nextFloat());
        require(supplied.nextLong() == expected.nextLong());
      } finally {
        Global.setSector(null);
        CampaignRandom.finish(null);
      }
    }
    System.out.println("PASS: Space Truckin config timer isolated from unrelated RC10 timers, explicit RNG preserved");
  }

  @SuppressWarnings("serial")
  private static final class Placed extends RuntimeException {}

  // Invoke the real mod up to its first assignment of the system coordinates.
  private static Vector2f placement(Class<?> generator) throws Exception {
    var location = new Vector2f();
    var system = stub(StarSystemAPI.class, (proxy, method, args) -> switch (method.getName()) {
      case "getLocation" -> location;
      case "setLightColor", "getTags", "initStar" -> throw new Placed();
      default -> throw new AssertionError(method);
    });
    var sector = stub(SectorAPI.class, (proxy, method, args) -> switch (method.getName()) {
      case "createStarSystem" -> system;
      default -> throw new AssertionError(method);
    });
    try {
      ((SectorGeneratorPlugin) generator.getConstructor().newInstance()).generate(sector);
      throw new AssertionError("Expected initial location");
    } catch (Placed ready) {
      require(location.x != 0 && Float.isFinite(location.x) && Float.isFinite(location.y));
    }
    return location;
  }

  private static Object[] simulate(long seed, boolean extra) throws Exception {
    var loader = new WorldCheck();
    var consumer = loader.route("data.scripts.world.WorldConsumer");
    loader.route("data.scripts.world.GABsystems.goat_Taivassija");
    var first = loader.route("data.scripts.world.systems.Anathema");
    var second = loader.route("data.scripts.world.systems.Eremia");
    var math = loader.route("org.lazywizard.lazylib.MathUtils");
    var integer = math.getMethod("getRandomNumberInRange", int.class, int.class);
    var source = (Random) math.getMethod("getRandom").invoke(null);
    source.setSeed(extra ? 140 : 52);
    Random reference = new Random(extra ? 52 : 94);
    Misc.random.setSeed(extra ? 52 : 94);
    require(((Float) consumer.getMethod("direct").invoke(null)) == reference.nextFloat());
    CampaignRandom.start(seed);
    try {
      if (extra) {
        for (int i = 0; i < 32; i++) consumer.getMethod("distant").invoke(null);
      }
      Object[] result = new Object[8];
      result[0] = consumer.getMethod("draw").invoke(null);
      result[1] = consumer.getMethod("shuffled").invoke(null);
      result[2] = consumer.getMethod("implicit").invoke(null);
      result[3] = consumer.getMethod("direct").invoke(null);
      require((Integer) integer.invoke(null, 27, 27) == 27);
      var picks = new java.util.ArrayList<Integer>();
      for (int i = 0; i < 32; i++) {
        int value = (Integer) integer.invoke(null, extra ? 7 : -1, extra ? -1 : 7);
        require(value >= -1 && value <= 7);
        picks.add(value);
      }
      require(source.nextInt() == new Random(extra ? 140 : 52).nextInt());
      result[7] = picks;
      require((Integer) consumer.getMethod("explicit").invoke(null) == new Random(91L).nextInt());
      require(consumer.getMethod("alias").invoke(null) == Misc.random);
      require(Misc.random.nextFloat() == reference.nextFloat());
      if (extra) {
        result[5] = placement(second);
        result[4] = placement(first);
      } else {
        result[4] = placement(first);
        result[5] = placement(second);
      }
      var off = new java.util.concurrent.FutureTask<Boolean>(CampaignRandom::active);
      Thread.ofPlatform().start(off).join();
      require(!off.get());
      CampaignRandom.enterSimulation();
      result[6] = consumer.getMethod("draw").invoke(null);
      require(!result[0].equals(result[6]));
      return result;
    } finally {
      var path = Path.of("streams.tsv");
      CampaignRandom.finish(path);
      List<String> rows = Files.readAllLines(path);
      require(rows.size() == (extra ? 10 : 9) && !CampaignRandom.active());
    }
  }

  // Magellan explicitly derives a private stream from one long of RC10's seeded generator.
  private static void magellan(Class<?> type, long seed) throws Exception {
    StarSystemGenerator.random.setSeed(seed);
    var source = new Random(seed);
    var names = type.getDeclaredField("strings");
    names.setAccessible(true);
    for (int i = 0; i < 10; i++) {
      var generator = type.getConstructor().newInstance();
      var local = new Random(source.nextLong());
      local.nextFloat();
      var choices = (String[]) names.get(generator);
      require(choices[local.nextInt(choices.length)].equals(type.getField("StarName").get(generator)));
    }
    require(StarSystemGenerator.random.nextLong() == source.nextLong());
  }

  private static void abyssLoot(Class<?> type, long seed) throws Exception {
    var implicit = type.getMethod("getAbyssLootID", String.class, float.class);
    var explicit = type.getMethod("getAbyssLootID", String.class, float.class, Random.class);
    String site = "org/selkie/zea/world/PrepareAbyss.getAbyssLootID(Ljava/lang/String;F)Ljava/lang/String;/new";
    var seeds = SimulationRandomStream.named(SimulationRandomStream.mix(seed), site);
    for (int i = 0; i < 16; i++) {
      var reference = explicit.invoke(null, "zea_dusk", .5f, new Random(seeds.nextLong()));
      require(reference.equals(implicit.invoke(null, "zea_dusk", .5f)));
    }
  }

  // The chosen gate decides whether Relic.generate creates a new constellation.
  // Stop at the existing system's first tag or RC10's first request for a young star spec.
  private static void alkemia() throws Exception {
    var loader = new WorldCheck();
    try (var file = loader.getResourceAsStream("data/scripts/tools/Helpers$1.class")) {
      byte[] helper = file.readAllBytes();
      loader.defineClass(null, helper, 0, helper.length);
    }
    loader.route("data.scripts.tools.Helpers");
    var relic = loader.route("data.scripts.world.systems.Relic");
    var generate = relic.getMethod("generate", SectorAPI.class);
    var gates = new ArrayList<SectorEntityToken>();
    var economy = stub(EconomyAPI.class, (p, method, args) -> List.of());
    var previous = Global.getSettings();
    Global.setSector(stub(SectorAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getEconomy" -> economy;
      case "getEntitiesWithTag" -> gates;
      default -> throw new AssertionError(method);
    }));
    var outcomes = new ArrayList<Boolean>();
    Global.setSettings(stub(com.fs.starfarer.api.SettingsAPI.class, (p, method, args) -> {
      if (method.getName().equals("getSpec") && args[1].equals("YOUNG")) {
        outcomes.add(false);
        throw new Placed();
      }
      return method.invoke(previous, args);
    }));
    for (boolean existing : List.of(true, false)) {
      var system = stub(StarSystemAPI.class, (p, method, args) -> switch (method.getName()) {
        case "hasPulsar", "isEnteredByPlayer", "hasTag" -> false;
        case "getEntitiesWithTag" -> List.of();
        case "isInConstellation" -> existing;
        case "addTag" -> {
          outcomes.add(true);
          throw new Placed();
        }
        default -> throw new AssertionError(method);
      });
      gates.add(stub(SectorEntityToken.class, (p, method, args) -> system));
    }
    CampaignRandom.start(123456L);
    try {
      var seeds = SimulationRandomStream.named(SimulationRandomStream.mix(123456L),
          "data/scripts/tools/Helpers.findGateSystemWithPlanets()Lcom/fs/starfarer/api/campaign/StarSystemAPI;/new");
      for (int i = 0; i < 16; i++) {
        try {
          generate.invoke(relic.getConstructor().newInstance(), Global.getSector());
          throw new AssertionError();
        } catch (java.lang.reflect.InvocationTargetException error) {
          if (!(error.getCause() instanceof Placed)) throw error;
        }
        require(outcomes.get(i) == (new Random(seeds.nextLong()).nextFloat() < .5f));
      }
      require(outcomes.contains(true) && outcomes.contains(false));
    } finally {
      CampaignRandom.finish(null);
      Global.setSettings(previous);
      Global.setSector(null);
    }
    System.out.println("PASS: Alkemia gate choice, existing system and RC10 constellation creation branches");
  }

  private static void jaydee(Class<?> type, long seed) throws Exception {
    var method = type.getMethod("shuffleLocation", StarSystemAPI.class, Boolean.class, Float.class, Float.class,
        Float.class, Float.class);
    var location = new Vector2f();
    var target = stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getLocation" -> location;
      default -> throw new AssertionError(m);
    });
    String site = type.getName().replace('.', '/') + ".shuffleLocation"
        + java.lang.invoke.MethodType.methodType(method.getReturnType(), method.getParameterTypes()).descriptorString()
        + "/draw";
    var random = SimulationRandomStream.named(SimulationRandomStream.mix(seed), site);
    Global.setSector(stub(SectorAPI.class, (p, m, args) -> List.of()));
    try {
      require((Boolean) method.invoke(null, target, false, 50000f, 60000f, -30000f, -20000f));
      require(location.x == Math.round(random.nextDouble() * 10000 + 50000));
      require(location.y == Math.round(random.nextDouble() * 10000 - 30000));
    } finally {
      Global.setSector(null);
    }
  }

  // The full Ark callback chooses a system, sets an orbit and stores a separate salvage seed.
  private static void ark(ModPlugin plugin, long seed) {
    String key = "data/plugins/AodCryosleeperPLugin.onNewGameAfterProcGen()V/";
    var expected = new ArrayList<Integer>();
    var systems = new ArrayList<StarSystemAPI>();
    var actual = new ArrayList<Object>();
    var memory = new HashMap<String, Object>();
    var values = stub(MemoryAPI.class, (p, method, args) -> memory.put((String) args[0], args[1]));
    var star = stub(PlanetAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getRadius" -> 700f;
      case "getOrbit" -> null;
      default -> throw new AssertionError(method);
    });
    var ark = stub(CustomCampaignEntityAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getMemoryWithoutUpdate" -> values;
      case "setOrbit" -> null;
      case "setCircularOrbit" -> {
        require(args[0] == star);
        actual.addAll(Arrays.asList(args).subList(1, 4));
        yield null;
      }
      default -> throw new AssertionError(method);
    });
    for (int i = 0; i < 12; i++) {
      int system = i;
      expected.add(i);
      systems.add(stub(StarSystemAPI.class, (p, method, args) -> switch (method.getName()) {
        case "hasTag" -> args[0].equals("theme_derelict");
        case "getEntitiesWithTag" -> List.of();
        case "addCustomEntity" -> {
          actual.add(system);
          yield ark;
        }
        case "getStar" -> star;
        default -> throw new AssertionError(method);
      }));
    }
    var player = stub(FactionAPI.class, (p, method, args) -> "player");
    Global.setSector(stub(SectorAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getStarSystems" -> systems;
      case "getPlayerFaction" -> player;
      default -> throw new AssertionError(method);
    }));
    Misc.random.setSeed(54L);
    StarSystemGenerator.random.setSeed(13L);
    try {
      plugin.onNewGameAfterProcGen();
    } finally {
      Global.setSector(null);
    }
    long phase = SimulationRandomStream.mix(seed);
    Collections.shuffle(expected, SimulationRandomStream.named(phase, key + "shuffle"));
    var orbit = SimulationRandomStream.named(phase, key + "direct");
    float period = 2000f / (20f + orbit.nextFloat() * 5f);
    require(systems.isEmpty() && actual.equals(List.of(expected.getFirst(), orbit.nextFloat() * 360f, 2000f, period)));
    var salvage = new Random(13L);
    require(memory.get("$salvageSeed").equals(salvage.nextLong()));
    require(StarSystemGenerator.random.nextLong() == salvage.nextLong());
    require(Misc.random.nextLong() == new Random(54L).nextLong());
  }

  private static void binaryNames() throws Exception {
    var loader = new WorldCheck();
    String owner = "data.scripts.campaign.fleet.Jc_FleetNamerUtil";
    var binary = loader.route(owner).getMethod("getRandomBinary", int.class);
    var consumer = loader.route("data.scripts.world.WorldConsumer");
    for (long seed : List.of(123456L, 123457L)) {
      Misc.random.setSeed(453L);
      var original = new Random(453L);
      var source = SimulationRandomStream.named(SimulationRandomStream.mix(seed),
          owner.replace('.', '/') + ".getRandomBinary(I)Ljava/lang/String;/direct");
      CampaignRandom.start(seed);
      try {
        for (int i = 0; i < 2; i++) {
          var expected = new StringBuilder();
          for (int j = 0; j < 4; j++) expected.append(source.nextInt(2));
          require(binary.invoke(null, 4).equals(expected.toString()));
        }
        require(consumer.getMethod("aliasBound").invoke(null).equals(original.nextInt(7)));
        require(consumer.getMethod("runtimeBound", int.class).invoke(null, 6).equals(original.nextInt(6)));
        try {
          consumer.getMethod("invalidBound").invoke(null);
          throw new AssertionError("Invalid nextInt bound was accepted");
        } catch (java.lang.reflect.InvocationTargetException e) {
          require(e.getCause() instanceof IllegalArgumentException);
        }
      } finally {
        CampaignRandom.finish(null);
      }
      var expected = new StringBuilder();
      for (int j = 0; j < 32; j++) expected.append(original.nextInt(2));
      require(binary.invoke(null, 32).equals(expected.toString()));
    }
    System.out.println("PASS: real JC binary names, literal bounds, invalid bounds, aliases and inactive draws");
  }

  // Stop at the first access to terrain in the real addSystemwideNebula.
  private static void nebulaLocations() throws Exception {
    var type = new WorldCheck().route("data.scripts.world.nightcross.NAGen");
    var instance = type.getConstructor().newInstance();
    var field = type.getField("random");
    var original = (Random) field.get(null);
    var method = type.getMethod("genplanetarynebulas", SectorAPI.class);
    var spec = stub(com.fs.starfarer.api.campaign.PlanetSpecAPI.class, (p, m, args) -> "star_white");
    var star = stub(PlanetAPI.class, (p, m, args) -> spec);
    var system = stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
      case "getStar" -> star;
      case "isProcgen" -> true;
      case "hasSystemwideNebula", "isDeepSpace" -> false;
      case "getAllEntities" -> throw new Placed();
      default -> throw new AssertionError(m);
    });
    var sector = stub(SectorAPI.class, (p, m, args) -> List.of(system));
    String site =
        "data/scripts/world/nightcross/NAGen.genplanetarynebulas(Lcom/fs/starfarer/api/campaign/SectorAPI;)V/direct";
    original.setSeed(100L);
    CampaignRandom.start(123456L);
    try {
      for (boolean replacement : List.of(false, true)) {
        if (replacement) field.set(null, new Random(91L));
        Random expected =
            replacement ? new Random(91L) : SimulationRandomStream.named(SimulationRandomStream.mix(123456L), site);
        for (int i = 0; i < 128; i++) {
          boolean selected = false;
          try {
            method.invoke(instance, sector);
          } catch (java.lang.reflect.InvocationTargetException e) {
            if (!(e.getCause() instanceof Placed)) throw e;
            selected = true;
          }
          require(selected == (expected.nextFloat() < .1d));
        }
      }
    } finally {
      field.set(null, original);
      CampaignRandom.finish(null);
    }
    require(original.nextLong() == new Random(100L).nextLong());
    require(CampaignRandom.nebula(original, site) == original);
    System.out.println("PASS: Nightcross white-star nebula sites and explicit replacement generator");
  }

  private static void starVariants() throws Exception {
    var loader = new WorldCheck();
    loader.route("data.scripts.US_modPlugin");
    loader.route("data.scripts.util.US_utils");
    loader.route("data.scripts.util.US_hyceanManager");
    loader.route("data.KS_utils");
    var type = loader.route("data.plugins.KS_ModPlugin");
    var systems = new ArrayList<StarSystemAPI>();
    var result = new ArrayList<Object>();
    for (int i = 0; i < 32; i++) {
      int index = i;
      var actual = stub(PlanetSpecAPI.class, (p, m, args) -> {
        result.add(args[0]);
        if (m.getName().equals("setRotation")) throw new Placed();
        return null;
      });
      var star = stub(PlanetAPI.class, (p, m, args) -> switch (m.getName()) {
        case "getTypeId" -> "star_yellow";
        case "getSpec" -> {
          result.add(index);
          yield actual;
        }
        default -> throw new AssertionError(m);
      });
      systems.add(stub(StarSystemAPI.class, (p, m, args) -> switch (m.getName()) {
        case "isProcgen", "hasTag" -> true;
        case "getType" -> StarSystemGenerator.StarSystemType.SINGLE;
        case "getStar" -> star;
        default -> throw new AssertionError(m);
      }));
    }
    var previous = Global.getSettings();
    var disco = stub(PlanetSpecAPI.class, (p, m, args) -> "KS_disco");
    Global.setSettings(stub(com.fs.starfarer.api.SettingsAPI.class, (p, m, args) -> List.of(disco)));
    Global.setSector(stub(SectorAPI.class, (p, m, args) -> systems));
    try {
      for (long seed : List.of(123456L, 123457L)) {
        result.clear();
        CampaignRandom.start(seed);
        try {
          ((ModPlugin) type.getConstructor().newInstance()).onNewGameAfterProcGen();
          throw new AssertionError("Missing selected star");
        } catch (Placed expected) {
          long phase = SimulationRandomStream.mix(seed);
          var stars = SimulationRandomStream.named(phase, "data/plugins/KS_ModPlugin.onNewGameAfterProcGen()V/new");
          var spin = SimulationRandomStream.named(phase,
              "data/KS_utils.convertToDisco(Lcom/fs/starfarer/api/campaign/PlanetAPI;)V/new");
          require(result
              .equals(List.of(new Random(stars.nextLong()).nextInt(32), new Random(spin.nextLong()).nextInt(80) - 40f,
                  new Random(spin.nextLong()).nextInt(60) - 30f, (new Random(spin.nextLong()).nextInt(25) + 15f)
                      * (new Random(spin.nextLong()).nextBoolean() ? -1f : 1f))));
        } finally {
          CampaignRandom.finish(null);
        }
      }
    } finally {
      Global.setSector(null);
      Global.setSettings(previous);
    }
    System.out.println("PASS: Known Skies star selection and rotation, Unknown Skies constructor sites");
  }

  public static void main(String[] args) throws Exception {
    com.fs.starfarer.api.Global
        .setSettings(stub(com.fs.starfarer.api.SettingsAPI.class, (p, method, params) -> switch (method.getName()) {
          case "getBoolean", "isDevMode" -> false;
          case "getColor" -> java.awt.Color.WHITE;
          case "getInt" -> 1;
          case "getFloat" -> 1f;
          default -> throw new AssertionError(method);
        }));
    Object[] reference = simulate(123456, false);
    require(Arrays.equals(reference, simulate(123456, true)));
    Object[] other = simulate(123457, true);
    for (int i = 0; i < other.length; i++) require(!reference[i].equals(other[i]));
    ArkgneisisCheck.check();
    LostSectorCheck.check();
    trucking();
    gameSeeds();
    weighted();
    TahlanCheck.check();
    TerrainCheck.check();
    KotlinWorldCheck.check();
    binaryNames();
    WorldOrbitCheck.check();
    WorldStationCheck.check();
    nebulaLocations();
    starVariants();
    WorldFleetCheck.check();
    WorldIndustryCheck.check();
    WorldFogCheck.check();
    WorldPirateCheck.check();
    WorldFreeholdCheck.check();
    WorldCrateCheck.check();
    WorldAsteroidsCheck.check();
    WorldVaultsCheck.check();
    WorldRoiderCheck.check();
    alkemia();
    var loader = new WorldCheck();
    loader.route("org.amazigh.foundry.scripts.everyframe.ASF_arkTechSpawnPlugin");
    var khamn = loader.route("data.scripts.world.systems.KhamnConstellation");
    var cryo = loader.route("data.plugins.AodCryosleeperPLugin");
    var abyss = loader.route("org.selkie.zea.world.PrepareAbyss");
    var jdp = loader.route("Jaydee8652.JaydeeProficiencies.utils.campaign.jdp_GenerationUtils");
    for (long seed : List.of(123456L, 123457L)) {
      CampaignRandom.start(seed);
      try {
        magellan(khamn, seed);
        abyssLoot(abyss, seed);
        jaydee(jdp, seed);
        ark((ModPlugin) cryo.getConstructor().newInstance(), seed);
      } finally {
        CampaignRandom.finish(null);
      }
    }
    System.out.println("PASS: ASF location RNG bytecode, Khamn names, Abyss loot, Ark orbit and explicit salvage seed");
    System.out.println("PASS: fixed Red Stripe coordinates, 12 GAB branches, explicit and injected RNG sources");
  }
}
