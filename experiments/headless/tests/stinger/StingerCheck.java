import com.starsector.prepatcher.headless.CombatEvent.Effect;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.plugins.ShipSystemStatsScript;
import com.starsector.prepatcher.headless.compat.MixedCallbacks;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.combat.*;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.compat.CombatEffects.StingerDraw;
import com.starsector.prepatcher.headless.CombatSeeds;
import java.nio.file.Path;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import org.lazywizard.lazylib.MathUtils;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the real mounted BR callback, including the original float array subscript. */
public final class StingerCheck extends ClassLoader {
  private static final long MOUNT = (1L << 32) + 1;
  private static final long ROUNDS_UP = 12979883L;
  private static Random rolls;

  public static double roll() {
    return rolls.nextDouble();
  }

  private static OnHitEffectPlugin load(byte[] bytes) throws Exception {
    var type = new StingerCheck().defineClass(null, bytes, 0, bytes.length);
    return (OnHitEffectPlugin) type.getConstructor().newInstance();
  }

  // Only supply reproducible Math.random() inputs to the reference. Keep d2f and aaload.
  private static byte[] reference(byte[] bytes) {
    var cf = ClassFile.of();
    return cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethods(
        m -> m.methodName().equalsString("onHit"), MethodTransform.transformingCode((b, element) -> {
          if (element instanceof InvokeInstruction i && i.owner().asInternalName().equals("java/lang/Math")
              && i.name().equalsString("random"))
            b.invokestatic(StingerCheck.class.describeConstable().orElseThrow(), "roll", i.typeSymbol());
          else b.with(element);
        })));
  }

  private static <T> T mock(Class<T> type, BiFunction<String, Object[], Object> calls) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
        (p, method, args) -> calls.apply(method.getName(), args)));
  }

  private record Draw(long mount, int kind, long bits) {
  }

  private static void run(OnHitEffectPlugin original, OnHitEffectPlugin updated, long seed) {
    var seeds = new CombatSeeds(seed, 1L);
    var weapons = new ArrayList<WeaponAPI>();
    var source = mock(ShipAPI.class, (method, args) -> {
      if (method.equals("getAllWeapons")) return weapons;
      throw new AssertionError(method);
    });
    weapons.add(mock(WeaponAPI.class, (method, args) -> {
      if (method.equals("getShip")) return source;
      throw new AssertionError(method);
    }));
    var shot = mock(DamagingProjectileAPI.class, (method, args) -> switch (method) {
      case "getWeapon" -> weapons.getFirst();
      case "getSource" -> source;
      case "getVelocity" -> new Vector2f(600, 0);
      case "getFacing" -> 0f;
      default -> throw new AssertionError(method);
    });
    var target = mock(ShipAPI.class, (method, args) -> switch (method) {
      case "getVelocity", "getLocation" -> new Vector2f();
      case "getFacing" -> 90f;
      case "getCollisionRadius" -> 42f;
      default -> throw new AssertionError(method);
    });
    var point = new Vector2f(4, 8);
    var damage = new ArrayList<Float>();
    int[] fx = new int[1];
    var engine = mock(CombatEngineAPI.class, (method, args) -> {
      switch (method) {
        case "applyDamage" -> {
          if (args[0] != target || args[1] != point || args[3] != DamageType.ENERGY || (float) args[4] != 0f
              || (boolean) args[5] || !(boolean) args[6] || args[7] != source)
            throw new AssertionError("Wrong damage parameters");
          damage.add((float) args[2]);
        }
        case "spawnExplosion", "addHitParticle" -> fx[0]++;
        default -> throw new AssertionError(method);
      }
      return null;
    });
    Global.setSoundPlayer(mock(SoundPlayerAPI.class, (method, args) -> {
      if (!method.equals("playSound")) throw new AssertionError(method);
      fx[0]++;
      return null;
    }));
    var expected = seeds.chance(MOUNT);
    double chance = expected.nextDouble();
    double index = expected.nextDouble();
    double next = expected.nextDouble();
    var amount = seeds.damage(MOUNT);
    float raw = amount.nextFloat();
    float first = 10f - 5f * raw;
    rolls = seeds.chance(MOUNT);
    MathUtils.getRandom().setSeed(seeds.damageSeed(MOUNT));
    try {
      original.onHit(shot, target, point, false, null, engine);
      if (seed == ROUNDS_UP || !damage.equals(List.of(first)) || fx[0] != 16)
        throw new AssertionError("Unexpected BR reference result");
    } catch (ArrayIndexOutOfBoundsException error) {
      if (seed != ROUNDS_UP || !(index < 1d && (float) index == 1f) || !damage.isEmpty() || fx[0] != 0) throw error;
      System.out.println("BR seed " + seed + " narrowed " + index + " to 1f before damage: " + error);
    }
    if (rolls.nextDouble() != next) throw new AssertionError("Reference roll count");
    float second = 10f - 5f * amount.nextFloat();
    for (boolean observe : new boolean[]{false, true}) {
      damage.clear();
      fx[0] = 0;
      var events = new ArrayList<Effect>();
      var draws = new ArrayList<Draw>();
      try (var battle = observe ? CombatEffects.open(seeds, (m, k, bits) -> draws.add(new Draw(m, k, bits)))
          : CombatEffects.open(seeds)) {
        if (observe) battle.observe(events::add);
        // A mod can emit a trail before its ship has been added to the engine.
        CombatEffects.trail(target, 1f);
        if (observe && (events.size() != 1 || events.removeFirst().source() != 0))
          throw new AssertionError("Unexpected identity before deployment");
        battle.register(List.of(source, target));
        updated.onHit(shot, target, point, false, null, engine);
        if (observe && !draws.equals(List.of(new Draw(MOUNT, StingerDraw.CHANCE, Double.doubleToRawLongBits(chance)),
            new Draw(MOUNT, StingerDraw.DAMAGE, Float.floatToRawIntBits(raw)),
            new Draw(MOUNT, StingerDraw.DAMAGE_TYPE, Double.doubleToRawLongBits(index)))))
          throw new AssertionError(draws);
        if (battle.id(target) != 2 || CombatEffects.chance(shot) != next
            || CombatEffects.damage(10f, 5f, shot) != second || !damage.equals(List.of(first)) || fx[0] != 0
            || events.size() != (observe ? 1 : 0))
          throw new AssertionError("Changed Stinger state, seed " + seed + " observe " + observe);
        if (observe && (events.getFirst().source() != 2 || events.getFirst().kind() != CombatEffects.IMPACT))
          throw new AssertionError(events);
      }
    }
  }

  /** A malicious observer draws from an unmounted Stinger while reading elapsed time. */
  private static void observerCheck() throws Exception {
    var source = mock(ShipAPI.class, (method, args) -> {
      throw new AssertionError(method);
    });
    var shot = mock(DamagingProjectileAPI.class, (method, args) -> switch (method) {
      case "getSource" -> source;
      case "getWeapon" -> null;
      default -> throw new AssertionError(method);
    });
    SimulationRandom.start(42);
    long initial = SimulationRandom.fingerprint();
    SimulationRandom.dump(0);
    int tick = 0;
    for (var draw : List.<Runnable>of(() -> CombatEffects.chance(shot), () -> CombatEffects.damageTypeRoll(shot),
        () -> CombatEffects.damage(1f, 1f, shot))) {
      var engine = mock(CombatEngineAPI.class, (method, args) -> switch (method) {
        case "getTotalElapsedTime" -> {
          draw.run();
          yield 0f;
        }
        case "getShips", "getProjectiles", "getMissiles", "getBeams" -> List.of();
        default -> throw new AssertionError(method);
      });
      long after;
      try (var battle = CombatEffects.open(new CombatSeeds(42, 1), SimulationRandom::stingerDraw);
          var trace = new StateTrace(Path.of("bad-" + tick + ".tsv"))) {
        battle.register(List.of(source));
        SimulationRandom.pause();
        try {
          trace.commit(engine, tick);
          throw new AssertionError("Undetected observer draw " + tick);
        } catch (IllegalStateException expected) {
          if (!"Trace consumed simulation RNG".equals(expected.getMessage())) throw expected;
        } finally {
          SimulationRandom.resume();
        }
        after = SimulationRandom.fingerprint();
      }
      if (after != SimulationRandom.fingerprint()) throw new AssertionError("Draw lost on close");
      SimulationRandom.dump(++tick);
    }
    SimulationRandom.report();
    SimulationRandom.start(42);
    if (initial != SimulationRandom.fingerprint()) throw new AssertionError("State leaked into next battle");
    SimulationRandom.report();
  }

  private static byte[] adapt(String name, byte[] bytes) {
    byte[] out = MixedCallbacks.apply(name, bytes);
    if (!Arrays.equals(out, new CombatAdapters().transform(null, name, null, null, bytes)))
      throw new AssertionError("CLI and library differ for " + name);
    if (MixedCallbacks.apply(name + "$Other", bytes) != null) throw new AssertionError("Unexpected target");
    try {
      MixedCallbacks.apply(name, out);
      throw new AssertionError("Reapplied " + name);
    } catch (IllegalArgumentException expected) {
      return out;
    }
  }

  private static void thrust(ShipSystemStatsScript system) {
    Global.setSettings(mock(SettingsAPI.class, (method, args) -> switch (method) {
      case "getBoolean" -> false;
      case "getInt" -> 1;
      case "getFloat" -> 1f;
      case "getColor" -> java.awt.Color.WHITE;
      default -> throw new AssertionError(method);
    }));
    Global.setCombatEngine(mock(CombatEngineAPI.class, (method, args) -> {
      if (method.equals("isPaused")) return false;
      throw new AssertionError(method);
    }));
    for (boolean observe : new boolean[]{false, true}) {
      var events = new ArrayList<Effect>();
      var velocity = new Vector2f();
      var controller = mock(ShipEngineControllerAPI.class, (method, args) -> method.equals("isAccelerating"));
      var ship = mock(ShipAPI.class, (method, args) -> switch (method) {
        case "getEngineController" -> controller;
        case "getFacing" -> 90f;
        case "getVelocity" -> velocity;
        case "getLocation" -> {
          if (!observe) throw new AssertionError("Unobserved position");
          yield new Vector2f();
        }
        case "getCollisionRadius" -> 10f;
        default -> throw new AssertionError(method);
      });
      var turn = new MutableStat(10f);
      var rate = new MutableStat(10f);
      var deceleration = new MutableStat(10f);
      var stats = mock(MutableShipStatsAPI.class, (method, args) -> switch (method) {
        case "getEntity" -> ship;
        case "getTurnAcceleration" -> turn;
        case "getMaxTurnRate" -> rate;
        case "getDeceleration" -> deceleration;
        default -> throw new AssertionError(method);
      });
      try (var battle = CombatEffects.open(new CombatSeeds(42, 1))) {
        battle.register(List.of(ship));
        if (observe) battle.observe(events::add);
        system.apply(stats, "test", ShipSystemStatsScript.State.ACTIVE, .5f);
        if (velocity.x != 0f || velocity.y != 1f || turn.getModifiedValue() != 20f || rate.getModifiedValue() != 40f
            || deceleration.getModifiedValue() != 260f)
          throw new AssertionError("Wrong thrust or ship stats");
        if (events.size() != (observe ? 2 : 0) || observe && (events.getFirst().kind() != CombatEffects.TRAIL
            || events.getLast().kind() != CombatEffects.JET)) throw new AssertionError(events);
      }
    }
  }

  public static void main(String[] args) throws Exception {
    observerCheck();
    try (var in = StingerCheck.class.getResourceAsStream("/" + MixedCallbacks.WEAPON + ".class")) {
      var bytes = in.readAllBytes();
      var original = load(reference(bytes));
      var updated = load(adapt(MixedCallbacks.WEAPON, bytes));
      run(original, updated, 42L);
      run(original, updated, ROUNDS_UP);
    }
    try (var in = StingerCheck.class.getResourceAsStream("/" + MixedCallbacks.SYSTEM + ".class")) {
      var bytes = adapt(MixedCallbacks.SYSTEM, in.readAllBytes());
      var type = new StingerCheck().defineClass(null, bytes, 0, bytes.length);
      thrust((ShipSystemStatsScript) type.getConstructor().newInstance());
    }
    CombatAdapters.report(true);
    System.out.println("ApproLight thrust and callbacks OK with and without observation");
    System.out.println("Mounted Stinger OK with and without observation, both RNG streams checked");
  }
}
