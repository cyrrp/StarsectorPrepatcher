import com.starsector.prepatcher.headless.core.ArcGeometry;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.core.Rc10RandomCalls;
import com.starsector.prepatcher.headless.CombatEvent.Arc;
import com.fs.starfarer.api.util.IntervalUtil;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.BeamAPI;
import com.fs.starfarer.api.combat.BoundsAPI;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.impl.combat.RiftBeamEffect;
import com.fs.starfarer.api.impl.combat.ShockRepeaterOnFireEffect;
import com.fs.starfarer.api.util.Misc;
import arc.plugin.RunnableQueuePlugin;
import com.fs.starfarer.api.util.WeightedRandomPicker;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.combat.MutableShipStatsAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.loading.DamagingExplosionSpec;
import data.scripts.combat.RandomConsumer;
import com.fs.starfarer.renderers.VisualConsumer;
import org.lwjgl.util.vector.Vector2f;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.Instrumentation;
import java.util.*;
import org.lazywizard.lazylib.MathUtils;

public final class RandomChecks {
  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new java.lang.instrument.ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
    SimulationRandom.register(inst);
  }

  static void require(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  static <T> T stub(Class<T> type, java.lang.reflect.InvocationHandler handler) {
    return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  static void explosions() {
    var dynamic = stub(DynamicStatsAPI.class, (p, method, args) -> switch ((String) args[0]) {
      case "explosion_radius_mult" -> 1f;
      case "explosion_damage_mult" -> 1.25f;
      default -> throw new AssertionError(method);
    });
    var stats = stub(MutableShipStatsAPI.class, (p, method, args) -> {
      if (method.getName().equals("getDynamic")) return dynamic;
      throw new AssertionError(method);
    });
    var ship = stub(ShipAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getCollisionRadius" -> 64f;
      case "getMaxFlux" -> 4000f;
      case "getMutableStats" -> stats;
      default -> throw new AssertionError(method);
    });
    var explosion = SimulationRandom.Domain.SHIP_EXPLOSION;
    var expected = new float[64];
    SimulationRandom.start(42);
    for (int i = 0; i < expected.length; i++) {
      float value = (float) SimulationRandom.draw(explosion.ordinal());
      expected[i] = 4000f * (0.5f + 0.5f * value) * 1.25f;
    }
    long fingerprint = SimulationRandom.fingerprint();
    SimulationRandom.report();
    SimulationRandom.start(42);
    for (float damage : expected) {
      var spec = DamagingExplosionSpec.explosionSpecForShip(ship);
      require(spec.getMaxDamage() == damage && spec.getMinDamage() == 0f && spec.getRadius() == 128f);
    }
    require(SimulationRandom.fingerprint() == fingerprint);
    SimulationRandom.report();
  }

  static void shardDelay() throws ReflectiveOperationException {
    var type = Class.forName("com.fs.starfarer.api.impl.hullmods.ShardSpawner$ShardSpawnerData");
    var create = type.getConstructor();
    var delay = type.getDeclaredField("delay");
    delay.setAccessible(true);
    SimulationRandom.start(42);
    float[] expected = new float[32];
    for (int i = 0; i < expected.length; i++)
      expected[i] = 2f + (float) SimulationRandom.draw(SimulationRandom.Domain.SHARD.ordinal());
    SimulationRandom.report();
    SimulationRandom.start(42);
    for (float value : expected) {
      SimulationRandom.draw(SimulationRandom.Domain.SHARD_FX.ordinal());
      require(delay.getFloat(create.newInstance()) == value);
    }
    SimulationRandom.report();
  }

  static void settings() {
    Global.setSettings(stub(SettingsAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getBoolean" -> false;
      case "getColor" -> java.awt.Color.WHITE;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      case "getAngleInDegreesFast" -> 90f; // fixed vertical beam
      default -> throw new AssertionError(method);
    }));
  }

  static void riftOffsets() {
    var beam = stub(BeamAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getFrom" -> new Vector2f();
      case "getRayEndPrevFrame" -> new Vector2f(0, 1800);
      case "getLengthPrevFrame" -> 1800f;
      default -> throw new AssertionError(method);
    });
    var expected = new Vector2f[32];
    for (long seed : new long[]{150, 580}) {
      Misc.random.setSeed(seed);
      SimulationRandom.start(42);
      var effect = new RiftBeamEffect();
      for (int i = 0; i < expected.length; i++) {
        var point = effect.pickNoTargetDest(beam, null, null);
        if (expected[i] == null) expected[i] = point;
        else require(point.x == expected[i].x && point.y == expected[i].y);
        if (i <= SimulationRandom.TRACE_LIMIT && SimulationRandom.TRACE_LIMIT > 0) SimulationRandom.dump(i);
      }
      require(Misc.random.nextLong() == new Random(seed).nextLong());
      SimulationRandom.report();
      Misc.random.setSeed(seed);
      effect.pickNoTargetDest(beam, null, null);
      var original = new Random(seed);
      original.nextFloat();
      original.nextFloat();
      require(Misc.random.nextLong() == original.nextLong());
    }
  }

  static void visualArc() throws ReflectiveOperationException {
    var weapon = stub(WeaponAPI.class, (p, method, args) -> switch (method.getName()) {
      case "getRange" -> 24600f;
      case "getCurrAngle" -> 0f;
      default -> throw new AssertionError(method);
    });
    var shot = stub(DamagingProjectileAPI.class, (p, method, args) -> {
      if (method.getName().equals("getLocation")) return new Vector2f();
      throw new AssertionError(method);
    });
    var arc = Class.forName("com.fs.starfarer.combat.systems.EmpArcVisual").getConstructors()[0];
    var shock = new ShockRepeaterOnFireEffect();
    int slot = SimulationRandom.Domain.WEAPON.ordinal();
    SimulationRandom.start(42);
    double expected = SimulationRandom.draw(slot);
    SimulationRandom.report();
    long fingerprint = 0;
    for (long seed : new long[]{150, 580}) {
      Misc.random.setSeed(seed);
      SimulationRandom.start(42);
      var end = shock.pickNoTargetDest(shot, weapon, null);
      ArcGeometry.recording(true);
      var actual =
          arc.newInstance(new Vector2f(), null, end, null, 10f, java.awt.Color.WHITE, java.awt.Color.WHITE, null);
      var captured = new java.util.ArrayList<Arc>();
      ArcGeometry.drain(captured::add);
      ArcGeometry.drain(captured::add);
      ArcGeometry.recording(false);
      require(captured.size() == 1 && captured.getFirst().width() == 10f && captured.getFirst().toX() == end.x
          && captured.getFirst().toY() == end.y);
      var entity = (com.fs.starfarer.api.combat.EmpArcEntityAPI) actual;
      entity.setWarping(.5f);
      SimulationRandom.reportArcs();
      var graphic = actual.getClass().getDeclaredField("graphic");
      graphic.setAccessible(true);
      var visual = graphic.get(actual);
      var lists = java.util.Arrays.stream(visual.getClass().getDeclaredFields())
          .filter(f -> f.getType() == java.util.List.class).toList();
      require(lists.size() == 2);
      for (var field : lists) {
        field.setAccessible(true);
        var list = (java.util.List<?>) field.get(visual);
        require(Boolean.getBoolean("deferArcs") ? list.isEmpty() : list.size() > 10000);
      }
      require(SimulationRandom.draw(slot) == expected);
      require(Misc.random.nextLong() == new Random(seed).nextLong());
      if (seed == 150) fingerprint = SimulationRandom.fingerprint();
      else require(SimulationRandom.fingerprint() == fingerprint);
      SimulationRandom.report();
    }
    ArcChecks.coordinates();
  }

  static void hullSplit(String file) throws Exception {
    var tess = Class.forName("com.fs.starfarer.util.Tesselator");
    var config = Class.forName(tess.getName() + "$o");
    var bound = Class.forName("com.fs.starfarer.combat.E.String");
    var points = tess.getMethod("super", bound);
    var split = tess.getMethod("super", bound, config);
    var field = tess.getDeclaredField("class");
    field.setAccessible(true);
    var original = (Random) field.get(null);
    var hull = new org.json.JSONObject(java.nio.file.Files.readString(java.nio.file.Path.of(file)));
    var xy = hull.getJSONArray("bounds");
    List<Integer> expected = null;
    for (long seed : new long[]{150, 580}) {
      original.setSeed(seed);
      SimulationRandom.start(1858527325L);
      var shape = (BoundsAPI) bound.getConstructor().newInstance();
      for (int i = 0; i < xy.length(); i += 2) {
        int j = (i + 2) % xy.length();
        shape.addSegment((float) xy.getDouble(i), (float) xy.getDouble(i + 1), (float) xy.getDouble(j),
            (float) xy.getDouble(j + 1));
      }
      var settings = config.getConstructor().newInstance();
      config.getField("class").set(settings, points.invoke(null, shape));
      config.getField("Ó00000").set(settings, points.invoke(null, shape));
      config.getField("Ö00000").set(settings, ShipAPI.HullSize.CAPITAL_SHIP);
      var parts = (List<?>) split.invoke(null, shape, settings);
      require(parts.size() == 2);
      var result = new ArrayList<Integer>();
      for (Object part : parts) {
        var polygon = (List<?>) part.getClass().getField("Object").get(part);
        result.add(polygon.size());
        for (Object vertex : polygon) {
          var point = (Vector2f) vertex;
          result.add(Float.floatToRawIntBits(point.x));
          result.add(Float.floatToRawIntBits(point.y));
        }
      }
      if (expected == null) expected = result;
      else require(expected.equals(result));
      require(field.get(null) == original && original.nextLong() == new Random(seed).nextLong());
      SimulationRandom.report();
    }
  }

  static void queueClock() throws Exception {
    // The real plugin's static initializer runs before the first start(), just as in ScriptStore.
    var plugin = new RunnableQueuePlugin();
    var field = RunnableQueuePlugin.class.getDeclaredField("interval");
    field.setAccessible(true);
    var original = (IntervalUtil) field.get(null);
    require(original.getMinInterval() == 0.01f && original.getMaxInterval() == 0.1f);
    SimulationRandom.start(42);
    var expected = new IntervalUtil(original.getMinInterval(), original.getMaxInterval());
    int due = 0;
    for (int i = 1; i <= 8; i++) {
      expected.advance(1f / 60f);
      if (due == 0 && expected.intervalElapsed()) due = i;
    }
    require(due > 0);
    long fingerprint = SimulationRandom.fingerprint();
    SimulationRandom.report();
    for (float initial : new float[]{0.082f, 0.097f}) {
      original.forceCurrInterval(initial); // Vanilla would run the task on step 5 or 6.
      int[] now = {0}, fired = {0}, calls = {0};
      RunnableQueuePlugin.queueTask(() -> {
        fired[0] = now[0];
        calls[0]++;
      }, 1);
      SimulationRandom.start(42);
      plugin.init(null);
      for (now[0] = 1; now[0] <= 8; now[0]++) plugin.advance(1f / 60f, List.of());
      require(fired[0] == due && calls[0] == 1 && SimulationRandom.fingerprint() == fingerprint);
      SimulationRandom.report();
      require(field.get(null) == original && SimulationRandom.queueClock(original) == original);
      require(original.getElapsed() == 0f && original.getIntervalDuration() == initial);
    }
  }

  // Compare named channels, including streams whose slots in the extended host differ.
  private static List<String> routes(ClassModel model, Class<?> runtime, Enum<?>[] channels) {
    var sites = new ArrayList<String>();
    var target = runtime.describeConstable().orElseThrow();
    for (var method : model.methods()) {
      if (method.code().isEmpty()) continue;
      Instruction prior = null;
      for (var e : method.code().get()) {
        if (e instanceof InvokeInstruction i && i.owner().asSymbol().equals(target)) {
          String site = i.name().stringValue();
          var args = i.typeSymbol().parameterList();
          if (!args.isEmpty() && args.getLast().equals(java.lang.constant.ConstantDescs.CD_int)) {
            int slot = (Integer) ((ConstantInstruction) prior).constantValue();
            site += "/" + channels[slot].name();
          }
          sites.add(method.methodName().stringValue() + method.methodType().stringValue() + "/" + site);
        }
        if (e instanceof Instruction op) prior = op;
      }
    }
    return sites;
  }

  static int inspect(String name, String... hooks) throws Exception {
    var loader = RandomChecks.class.getClassLoader();
    byte[] raw;
    try (var in = loader.getResourceAsStream(name + ".class")) {
      raw = in.readAllBytes();
    }
    raw = com.starsector.prepatcher.agent.RepairFixture.apply(name, raw);
    var transformer = new SimulationRandomCalls();
    byte[] transformed = transformer.transform(loader, name, null, null, raw);
    var cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(loader)));
    var errors = cf.verify(transformed);
    if (!errors.isEmpty()) throw new AssertionError(errors.getFirst());
    Set<String> requested = Set.of(hooks);
    var standalone = new Rc10RandomCalls();
    var reduced = standalone.transform(loader, name, null, null, raw);
    standalone.check();
    if (name.equals(ArcGeometry.GRAPHIC)) {
      var wrong = new Rc10RandomCalls() {
        @Override
        protected void draw(java.lang.classfile.CodeBuilder b, int slot, String owner, String method) {
          super.draw(b, CombatRandom.Domain.WEAPON.ordinal(), owner, method);
        }
      };
      require(wrong.transform(loader, name, null, null, raw) == null);
      try {
        wrong.check();
        throw new AssertionError("Shared EMP RNG accepted");
      } catch (IllegalStateException expected) {
        require(expected.getCause().getCause().getMessage().contains("Shared random stream"));
      }
    }
    if (name.startsWith("com/fs/") && !requested.contains("intervalCaller")) {
      require(reduced != null && cf.verify(reduced).isEmpty());
      var sites = routes(cf.parse(reduced), CombatRandom.class, CombatRandom.Domain.values());
      if (name.equals("com/fs/starfarer/combat/ai/attack/AttackAIModule")) {
        String selection = "(ILcom/fs/starfarer/combat/entities/Ship;)Lcom/fs/starfarer/combat/ai/attack/A;";
        var target = cf.parse(reduced).methods().stream()
            .filter(m -> m.methodName().equalsString("super") && m.methodType().equalsString(selection)).findFirst()
            .orElseThrow();
        require(target.findAttribute(Attributes.code()).orElseThrow().codeLength() < 8000);
        require(sites.stream().filter(s -> s.equals("super" + selection + "/draw/AI")).count() == 17);
        // A preceding transformer can occupy a pair whose second slot would be moved.
        var wide = cf.transformClass(cf.parse(raw), ClassTransform.transformingMethodBodies(
            m -> m.methodName().equalsString("super") && m.methodType().equalsString(selection), new CodeTransform() {
              @Override
              public void atStart(CodeBuilder b) {
                b.lconst_0().lstore(64).lload(64).pop2();
              }
              @Override
              public void accept(CodeBuilder b, CodeElement e) {
                b.with(e);
              }
            }));
        require(cf.verify(wide).isEmpty());
        var adapted = standalone.transformCombat(loader, name, wide);
        require(cf.verify(adapted).isEmpty());
        require(sites.equals(routes(cf.parse(adapted), CombatRandom.class, CombatRandom.Domain.values())));
      }
      if (name.endsWith("/DroneStrikeStats$DroneMissileScript"))
        require(sites.stream().filter(s -> s.endsWith("/DRONE_IMPACT")).toList()
            .equals(List.of("advance(F)V/stream/DRONE_IMPACT", "advance(F)V/stream/DRONE_IMPACT")));
      if (name.equals("com/fs/starfarer/renderers/damage/G")) {
        require(sites.stream().filter(s -> s.endsWith("/DAMAGE_LIGHT")).toList()
            .equals(List.of("o00000(FF)V/draw/DAMAGE_LIGHT", "o00000(FF)V/draw/DAMAGE_LIGHT")));
      }
      if (name.equals("com/fs/starfarer/renderers/damage/Object")) {
        require(sites.stream().filter(s -> s.equals("Ó00000()V/draw/RENDER")).count() == 3);
      }
      require(!sites.isEmpty());
      if (SimulationRandom.TRACE_LIMIT == 0)
        require(sites.equals(routes(cf.parse(transformed), SimulationRandom.class, SimulationRandom.Domain.values())));
    } else require(reduced == null);
    Set<String> missing = new HashSet<>(requested);
    int sites = 0;
    for (var m : cf.parse(transformed).methods()) if (m.code().isPresent()) {
      for (var e : m.code().get()) {
        if (e instanceof InvokeInstruction i
            && (i.owner().asInternalName().equals("SimulationRandom")
                || i.owner().asInternalName().equals("org/lazywizard/lazylib/MathUtils"))
            && requested.contains(i.name().stringValue())) {
          missing.remove(i.name().stringValue());
          sites++;
        }
      }
    }
    if (!missing.isEmpty()) throw new AssertionError(name + " missing " + missing);
    for (String excluded : List.of("java/util/Random", "data/scripts/weapons/StingerOnHitEffect",
        "originem/al/shipsystems/scripts/AL_ApproLightFluxStats",
        "com/fs/starfarer/renderers/damage/DebrisParticleSystem"))
      require(transformer.transform(loader, excluded, null, null, raw) == null);
    return sites;
  }

  static void noise() {
    RandomConsumer.draw();
    RandomConsumer.implicit();
    RandomConsumer.shuffle();
    new IntervalUtil(1f, 4f).randomize();
    MathUtils.getRandomNumberInRange(0f, 1f);
  }

  // Rendering can lazily initialize an engine glow before the weapon update. With
  // no display the update can run first. Both must see the same numeric inputs.
  static void engineGlow() {
    long seed = 379;
    long fingerprint = 0;
    for (boolean renderFirst : new boolean[]{true, false}) {
      var core = SimulationRandomStream.named(seed, "ENGINE");
      var glow = SimulationRandomStream.named(seed, "ENGINE_GLOW");
      var decals = SimulationRandomStream.named(seed, "RENDER");
      SimulationRandom.start(seed);
      try {
        require(SimulationRandom.engineGlowPhase() == core.nextDouble());
        SimulationRandom.deployed();
        if (renderFirst) require(SimulationRandom.engineGlowPhase() == glow.nextDouble());
        require(SimulationRandom.draw(SimulationRandom.Domain.ENGINE.ordinal()) == core.nextDouble());
        for (int i = 0; i < 3; i++)
          require(SimulationRandom.draw(SimulationRandom.Domain.RENDER.ordinal()) == decals.nextDouble());
        if (!renderFirst) require(SimulationRandom.engineGlowPhase() == glow.nextDouble());
        if (renderFirst) fingerprint = SimulationRandom.fingerprint();
        else require(SimulationRandom.fingerprint() == fingerprint);
      } finally {
        SimulationRandom.report();
      }
    }
  }

  static long[] run(long seed, boolean observe, boolean extraFx) throws Exception {
    var original = MathUtils.getRandom();
    original.setSeed(302L);
    var trail = MathUtils.class.getMethod("getRandomPointInCircle$simulation$TRAIL", Vector2f.class, float.class);
    var overload = MathUtils.class.getMethod("getRandomNumberInRange$simulation$OVERLOAD", float.class, float.class);
    var arc = MathUtils.class.getMethod("getRandomNumberInRange$simulation$ARC", float.class, float.class);
    SimulationRandom.start(seed);
    require(SimulationRandom.active());
    long[] result = new long[257];
    var picker = new WeightedRandomPicker<Integer>();
    for (int i = 0; i < 10; i++) picker.add(i);
    var timer = RandomConsumer.timer();
    int trace = Integer.getInteger("traceRng", 0);
    if (trace > 0) SimulationRandom.dump(0);
    if (observe) {
      long before = SimulationRandom.fingerprint();
      Thread worker = Thread.ofPlatform().start(RandomChecks::noise);
      worker.join();
      SimulationRandom.pause();
      SimulationRandom.pause();
      try {
        noise();
        SimulationRandom.resume();
        noise();
      } finally {
        SimulationRandom.resume();
      }
      require(before == SimulationRandom.fingerprint());
    }
    original.setSeed(302L);
    for (int i = 0; i < 256; i += 8) {
      if (extraFx) {
        SimulationRandom.draw(SimulationRandom.Domain.SMOKE.ordinal());
        VisualConsumer.consume();
        trail.invoke(null, new Vector2f(), 1f);
        overload.invoke(null, -5f, 5f);
        arc.invoke(null, -1f, 1f);
      }
      if (observe) SimulationRandom.fingerprint();
      result[i] = Double.doubleToRawLongBits(RandomConsumer.draw());
      result[i + 1] = RandomConsumer.implicit();
      result[i + 2] = RandomConsumer.shuffle();
      RandomConsumer.next(timer);
      if (i / 8 < trace) SimulationRandom.dump(1 + i / 8);
      result[i + 3] = Float.floatToRawIntBits(timer.getIntervalDuration());
      result[i + 4] = picker.pick();
      result[i + 5] = MathUtils.getRandomNumberInRange(0, 100000);
      result[i + 6] = SimulationRandom.gameSeed(System.nanoTime(), SimulationRandom.Domain.ENGINE.ordinal());
      var id = SimulationRandom.gameId();
      require(id.version() == 4 && id.variant() == 2);
      result[i + 7] = id.getMostSignificantBits() ^ id.getLeastSignificantBits();
    }
    result[256] = SimulationRandom.fingerprint();
    require(RandomConsumer.explicit() == new Random(737L).nextLong());
    require(result[256] == SimulationRandom.fingerprint());
    require(MathUtils.getRandom() == original && original.nextLong() == new Random(302L).nextLong());
    SimulationRandom.report();
    require(!SimulationRandom.active() && MathUtils.getRandom() == original);
    return result;
  }

  public static void main(String[] args) throws Exception {
    require(inspect("com/fs/starfarer/combat/entities/G$Oo", "engineGlowPhase") == 1);
    engineGlow();
    inspect("com/fs/starfarer/api/util/Misc", "gameId");
    inspect("com/fs/starfarer/combat/ai/attack/AttackAIModule", "draw");
    inspect(ArcGeometry.GRAPHIC, "draw");
    inspect("com/fs/starfarer/renderers/JitterRenderer", "gameSeed");
    inspect("com/fs/starfarer/renderers/damage/G", "draw");
    inspect("com/fs/starfarer/renderers/damage/Object", "draw");
    inspect("com/fs/starfarer/renderers/damage/ExplosionParticleSystem", "nextSeed");
    inspect("com/fs/starfarer/api/impl/hullmods/StealthMinefield", "draw", "nextSeed");
    for (String suffix : List.of("", "$ShardSpawnerData", "$ShardFadeInPlugin", "$1"))
      inspect("com/fs/starfarer/api/impl/hullmods/ShardSpawner" + suffix, "draw");
    inspect("com/fs/starfarer/api/loading/DamagingExplosionSpec", "draw");
    require(inspect("com/fs/starfarer/loading/specs/ifsuper", "draw") == 1);
    inspect("com/fs/starfarer/api/impl/combat/RiftBeamEffect", "draw", "stream");
    inspect("com/fs/starfarer/api/impl/combat/ShockRepeaterOnFireEffect", "stream");
    inspect("com/fs/starfarer/api/impl/combat/DroneStrikeStats$DroneMissileScript", "stream");
    inspect("com/fs/starfarer/api/impl/combat/RealityDisruptorChargeGlow", "draw", "stream");
    inspect("com/fs/starfarer/util/Tesselator", "splitSource");
    inspect("data/scripts/weapons/AL_OverloadCannonEveryFrameEffect", "lazy",
        "getRandomNumberInRange$simulation$OVERLOAD", "getRandomPointInCircle$simulation$OVERLOAD");
    inspect("org/magiclib/plugins/MagicTrailPlugin", "getRandomNumberInRange$simulation$TRAIL");
    inspect("org/magiclib/plugins/MagicAutoTrails", "getRandomPointInCircle$simulation$TRAIL");
    inspect("org/dark/graphics/plugins/ArcEffectOnOverload", "getRandomNumberInRange$simulation$ARC", "draw");
    inspect("com/fs/starfarer/api/util/IntervalUtil", "draw");
    inspect("com/fs/starfarer/api/util/WeightedRandomPicker", "draw");
    inspect("org/lazywizard/lazylib/MathUtils", "lazy");
    inspect("data/scripts/hullmods/SWP_ExcelsiorReactor", "excelsiorTarget", "draw");
    inspect("data/scripts/combat/hydrofoil/gunfx/PreComputedCoords", "hydrofoilCoords");
    inspect("org/dark/graphics/plugins/WeaponDamageSmoke", "draw");
    for (String name : List.of("global/ProjectileTracker", "VentModule", "movement/EngineController$Companion"))
      inspect("com/genir/aitweaks/core/shipai/" + name, "stream");
    noise(); // Unseeded startup is independent of the next simulation.
    long[] baseline = run(42, false, false);
    require(Arrays.equals(baseline, run(42, true, false)));
    long[] smoke = run(42, false, true);
    require(Arrays.equals(baseline, 0, 256, smoke, 0, 256));
    require(baseline[256] != smoke[256]);
    long[] other = run(42 + (1L << 48), false, false);
    for (int slot = 0; slot < 8; slot++) {
      boolean changed = false;
      for (int i = slot; i < 256; i += 8) changed |= baseline[i] != other[i];
      require(changed);
    }
    require(Arrays.equals(baseline, run(42, false, false)));
    explosions();
    shardDelay();
    queueClock();
    settings();
    SimulationRandom.start(42);
    RandomConsumer.gameSeed();
    if (SimulationRandom.TRACE_STREAMS) SimulationRandom.dump(0);
    RandomConsumer.gameSeed();
    SimulationRandom.report();
    riftOffsets();
    hullSplit(args[0]);
    visualArc();
    ExcelsiorCheck.run();
    JadeiteCheck.run();
    SurroundCheck.run();
    CoordsCheck.run(args[1]);
    SimulationRandom.start(5131);
    for (int i = 0; i < 2; i++) RandomConsumer.shuffle();
    RandomConsumer.gameSeed();
    SimulationRandom.draw(SimulationRandom.Domain.ENGINE.ordinal());
    SimulationRandom.draw(SimulationRandom.Domain.TIMER.ordinal());
    SimulationRandom.gameId();
    if (SimulationRandom.TRACE_LIMIT > 0) SimulationRandom.dump(0);
    RandomConsumer.shuffle();
    if (SimulationRandom.TRACE_LIMIT > 0) SimulationRandom.dump(1);
    SimulationRandom.report();
    if (SimulationRandom.TRACE_TIMERS > 0) {
      inspect("com/fs/starfarer/api/impl/hullmods/MissileAutoloader$MissileAutoloaderData", "intervalCaller");
      inspect("com/fs/starfarer/api/impl/hullmods/PeriodicMissileReload$PeriodicMissileReloadData", "intervalCaller");
    }
    System.out.printf("PASS fingerprint=%016x results=%08x%n", baseline[256], Arrays.hashCode(baseline));
  }
}
