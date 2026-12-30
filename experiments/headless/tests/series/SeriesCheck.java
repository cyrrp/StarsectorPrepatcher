package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.ProjectileSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;

/** Exercise the original listeners against A and B in the same class loader, with no game startup. */
public final class SeriesCheck {
  private static final List<DamagingProjectileAPI> shots = new ArrayList<>();
  private static final List<MissileAPI> missiles = new ArrayList<>();
  private static final RuntimeException fired = new RuntimeException("stop before audio and rendering");
  private static CombatEngineAPI recipient;
  private static ShipAPI source;

  public static void premain(String args, Instrumentation inst) {
    if ("library".equals(args) || System.getProperty("nextSeeds") != null) BattleStatics.register(inst);
  }

  private static void check(boolean ok) {
    if (!ok) throw new AssertionError();
  }

  private static <T> T stub(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
  }

  private static Object fallback(Object receiver, Method method, Object[] args) {
    return switch (method.getName()) {
      case "hashCode" -> System.identityHashCode(receiver);
      case "equals" -> receiver == args[0];
      case "getVelocity", "getLocation" -> new Vector2f();
      case "getFacing", "getMoveSpeed", "getWidth", "getTotalElapsedTime", "getCollisionRadius" -> 0f;
      case "getOwner" -> 0;
      case "isPaused" -> false;
      default -> throw new AssertionError(method);
    };
  }

  private static CombatEngineAPI engine() {
    return stub(CombatEngineAPI.class, (p, m, a) -> switch (m.getName()) {
      case "spawnProjectile" -> {
        check("FSD_Flow2".equals(a[2]));
        source = (ShipAPI) a[0];
        recipient = (CombatEngineAPI) p;
        throw fired;
      }
      case "getProjectiles" -> shots;
      case "getMissiles" -> missiles;
      case "getShipGrid", "getAllObjectGrid" ->
        stub(m.getReturnType(), (grid, method, args) -> Collections.emptyIterator());
      default -> fallback(p, m, a);
    });
  }

  private static ShipAPI ship(String id) {
    var data = new HashMap<String, Object>();
    data.put("FSD_DeepphasedInterface", false);
    var system = stub(ShipSystemAPI.class, (p, m, a) -> m.getName().equals("getEffectLevel") ? 1f : fallback(p, m, a));
    var weapon = stub(WeaponAPI.class, (p, m, a) -> m.getName().equals("getId") ? "FSD_Flow" : fallback(p, m, a));
    var hull = stub(ShipHullSpecAPI.class,
        (p, m, a) -> m.getName().equals("getHullId") ? "FSD_FallThought" : fallback(p, m, a));
    return stub(ShipAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getId" -> id;
      case "getAllWeapons" -> List.of(weapon);
      case "getHullSpec" -> hull;
      case "getMaxFlux" -> throw fired;
      case "getHullSize" -> ShipAPI.HullSize.DESTROYER;
      case "getSystem" -> system;
      case "getCustomData" -> data;
      case "setCustomData" -> data.put((String) a[0], a[1]);
      default -> fallback(p, m, a);
    });
  }

  private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
    var result = owner.getDeclaredField(name);
    result.setAccessible(true);
    return result;
  }

  private static void fire(ShipAPI ship, CombatEngineAPI expected) throws Exception {
    var listener = Class.forName(BattleStatics.FSD.replace('/', '.'));
    var instance = listener.getConstructor(ShipAPI.class).newInstance(ship);
    try {
      listener.getMethod("advance", float.class).invoke(instance, 1.01f);
      throw new AssertionError("Missing projectile");
    } catch (InvocationTargetException e) {
      if (e.getCause() != fired) throw e;
      check(source == ship && recipient == expected);
    }
  }

  @SuppressWarnings("deprecation") // Match the combat plugin's RC10 init callback.
  private static Map<?, ?> trackShots(int previous) throws Exception {
    var type = Class.forName(BattleStatics.ARC.replace('/', '.'));
    var handler = (EveryFrameCombatPlugin) type.getConstructor().newInstance();
    handler.init(Global.getCombatEngine());
    var positions = (Map<?, ?>) field(type, "projToLastPositions").get(null);
    check(positions.size() == previous);
    var spec = stub(ProjectileSpecAPI.class,
        (p, m, a) -> m.getName().equals("getId") ? "arc_dusk_super_shot" : fallback(p, m, a));
    for (int i = 0; i < 8; i++) {
      shots.add(stub(DamagingProjectileAPI.class,
          (p, m, a) -> m.getName().equals("getProjectileSpec") ? spec : fallback(p, m, a)));
      handler.advance(1f / 60, List.of());
      shots.clear();
    }
    handler.advance(1f / 60, List.of());
    check(positions.size() == previous + 8);
    return positions;
  }

  private static MissileAPI missile(ShipAPI source, int owner) {
    return stub(MissileAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getOwner" -> owner;
      case "getSource" -> source;
      case "getDamageAmount", "getMaxSpeed" -> 200f;
      case "isFading", "isFizzling" -> false;
      case "giveCommand", "setShineBrightness" -> null;
      default -> fallback(p, m, a);
    });
  }

  private static Map<?, ?> intercept(ShipAPI source, int previous) throws Exception {
    var type = Class.forName(BattleStatics.FDS.replace('/', '.'));
    var targets = (Map<?, ?>) field(type, "ANTIMISSILES").get(null);
    check(targets.size() == previous);
    var interceptor = missile(source, 0);
    var enemy = missile(ship("enemy"), 1);
    missiles.add(enemy);
    var ai = (MissileAIPlugin) type.getConstructor(MissileAPI.class, ShipAPI.class).newInstance(interceptor, source);
    ai.advance(1f / 60);
    missiles.clear();
    check(targets.size() == previous + 1 && targets.get(interceptor) == enemy);
    var inUse = (List<?>) type.getMethod("getAntimissiles").invoke(null);
    check(inUse.contains(enemy) && inUse.size() == targets.size());
    return targets;
  }

  private static Map<?, ?> fireBeam(ShipAPI source, int previous) throws Exception {
    var type = Class.forName(BattleStatics.VAYRA.replace('/', '.'));
    var intervals = (Map<?, ?>) field(type, "FIRE_INTERVALS").get(null);
    check(intervals.size() == previous);
    var stats = stub(WeaponAPI.DerivedWeaponStatsAPI.class,
        (p, m, a) -> m.getName().equals("getBurstFireDuration") ? 0.6f : fallback(p, m, a));
    var spec =
        stub(WeaponSpecAPI.class, (p, m, a) -> m.getName().equals("getDerivedStats") ? stats : fallback(p, m, a));
    var weapon = stub(WeaponAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getShip" -> source;
      case "getId" -> "vayra_electrobeam";
      case "getSpec" -> spec;
      case "toString" -> "beam weapon";
      default -> fallback(p, m, a);
    });
    var beam = stub(BeamAPI.class, (p, m, a) -> switch (m.getName()) {
      case "getWeapon" -> weapon;
      case "getDamageTarget" -> null;
      default -> fallback(p, m, a);
    });
    var effect = (BeamEffectPlugin) type.getConstructor().newInstance();
    effect.advance(1f / 60, Global.getCombatEngine(), beam);
    var interval = intervals.get(weapon);
    check(interval != null && intervals.size() == previous + 1);
    effect.advance(1f / 60, Global.getCombatEngine(), beam);
    check(intervals.get(weapon) == interval);
    return intervals;
  }

  @SuppressWarnings("deprecation") // Exercise the real plugin init only, with eleven synthetic rows.
  private static List<?> playlist(int previous) throws Exception {
    var type = Class.forName(BattleStatics.JKF.replace('/', '.'));
    var records = (List<?>) field(type, "ALL_MUSIC").get(null);
    check(records.size() == previous);
    var stubRows = new org.json.JSONArray();
    for (int i = 0; i < 11; i++) stubRows.put(new org.json.JSONObject().put("id", "row" + i).put("time", 1));
    var settings = Global.getSettings();
    Global.setSettings(stub(com.fs.starfarer.api.SettingsAPI.class,
        (p, method, args) -> method.getName().equals("loadCSV") ? stubRows : fallback(p, method, args)));
    try {
      var plugin = (EveryFrameCombatPlugin) type.getConstructor().newInstance();
      plugin.init(Global.getCombatEngine());
      check(records.size() == previous + 11);
      var original = List.copyOf(records);
      plugin.init(Global.getCombatEngine());
      check(records.size() == original.size() && records.containsAll(original));
      return records;
    } finally {
      Global.setSettings(settings);
    }
  }

  // At 60 Hz float accumulation first reaches 10s in 600 steps, 20s in 1201.
  // RC10 consumes the next draw on the following advance, including a fixed delay.
  private static void alarms(ClassLoader loader, boolean series) throws Exception {
    var type = Class.forName(BattleStatics.ALARMS.replace('/', '.'), true, loader);
    for (String id : List.of("interval8", "interval9")) {
      var field = type.getDeclaredField(id);
      field.setAccessible(true);
      var clock = (IntervalUtil) field.get(null);
      for (int battle = 1; battle <= 4; battle++) {
        int first = 0;
        for (int tick = 1; tick <= 1200; tick++) {
          if (first == 0 && clock.intervalElapsed()) first = tick;
          clock.advance(1f / 60f);
        }
        boolean fresh = series || battle == 1;
        check(first == (id.equals("interval8") ? (fresh ? 601 : 1) : (fresh ? 0 : battle)));
        BattleStatics.exit();
      }
    }
  }

  private static void tactical(boolean series) throws Exception {
    var type = Class.forName(BattleStatics.TACTICAL.replace('/', '.'));
    var assigned = type.getDeclaredField("autoAssignedRoles");
    assigned.setAccessible(true);
    var engine = Global.getCombatEngine();
    int[] tick = {0};
    Global.setCombatEngine(stub(CombatEngineAPI.class,
        (p, m, a) -> m.getName().equals("getTotalElapsedTime") ? tick[0] / 60f : fallback(p, m, a)));
    try {
      int[] expected = series ? new int[]{182, 182, 0, 182} : new int[]{182, 183, 0, 123};
      for (int battle = 0; battle < expected.length; battle++) {
        int steps = battle == 2 ? 60 : 1200;
        var plugin = (EveryFrameCombatPlugin) type.getConstructor().newInstance();
        int first = 0;
        for (tick[0] = 1; tick[0] <= steps; tick[0]++) {
          plugin.advance(1f / 60f, List.of());
          if (assigned.getBoolean(null) && first == 0) first = tick[0];
        }
        check(first == expected[battle]);
        BattleStatics.exit();
      }
      System.out.println("Yuki role assignment " + Arrays.toString(expected));
    } finally {
      Global.setCombatEngine(engine);
    }
  }

  private static void clocks(boolean series) throws Exception {
    var fields = new LinkedHashMap<Field, IntervalUtil>();
    // Combat Alarm Sounds ships as loose source. Exercise the child loader used by Janino.
    var compiler = new org.codehaus.janino.SimpleCompiler();
    compiler.cookFile(System.getProperty("alarms"));
    alarms(compiler.getClassLoader(), series);
    for (String id : List.of(BattleStatics.ETC, BattleStatics.UAF, BattleStatics.NIGHTCROSS)) {
      var owner = Class.forName(id.replace('/', '.'));
      for (var slot : owner.getDeclaredFields()) {
        if (!Modifier.isStatic(slot.getModifiers()) || slot.getType() != IntervalUtil.class) continue;
        slot.setAccessible(true);
        var clock = (IntervalUtil) slot.get(null);
        check(clock.getElapsed() == 0f && !clock.intervalElapsed());
        fields.put(slot, clock);
        clock.advance(clock.getIntervalDuration() * 1.33f);
        check(clock.getElapsed() > 0f && clock.intervalElapsed());
        if (slot.getName().equals("musicTimer")) slot.set(null, new IntervalUtil(1f, 1f));
      }
    }
    check(fields.size() == 5);
    BattleStatics.exit();
    for (var e : fields.entrySet()) {
      var clock = e.getValue();
      check(clock.intervalElapsed() != series && (clock.getElapsed() == 0f) == series);
      boolean replaced = e.getKey().getName().equals("musicTimer") && !series;
      check((e.getKey().get(null) == clock) != replaced);
      if (series) {
        clock.advance(.25f * clock.getIntervalDuration());
        check(!clock.intervalElapsed() && clock.getElapsed() > 0f);
      }
    }
    BattleStatics.exit();
    for (var clock : fields.values()) check((clock.getElapsed() == 0f) == series);
    System.out.println("Fixed clocks ETC/UAF/Nightcross/Combat Alarm Sounds reset=" + series);
  }

  public static void main(String[] args) throws Exception {
    var first = engine();
    if (args[0].equals("absent")) {
      BattleStatics.enter(first);
      BattleStatics.exit();
      return;
    }
    if (args[0].equals("mismatch")) {
      new BattleStatics().transform(null, BattleStatics.FSD, null, null, new byte[0]);
      try {
        BattleStatics.exit();
        throw new AssertionError("An unrecognized initializer must fail the probe");
      } catch (IllegalStateException expected) {
        check(expected.getCause() != null);
      }
      return;
    }
    boolean series = args[0].equals("series");
    clocks(series);
    tactical(series);
    var charge = Class.forName(BattleStatics.CHARGE.replace('/', '.'));
    var timer = field(charge, "ac");
    var advance = charge.getMethod("advanceInCombat", ShipAPI.class, float.class);
    int retained = 0;
    for (String id : List.of("A", "B")) {
      var current = id.equals("A") ? first : engine();
      Global.setCombatEngine(current);
      BattleStatics.enter(current);
      var sourceShip = ship(id);
      fire(sourceShip, series ? current : first);
      var positions = trackShots(retained * 8);
      var targets = intercept(sourceShip, retained);
      var timers = fireBeam(sourceShip, retained);
      var rows = playlist(retained * 11);
      // With a stale ac >= .45 the real code constructs one extra Random, then calls getMaxFlux().
      var probe = ship("charge");
      probe.getCustomData().put("Jadeite_currenthpplating", 1f);
      probe.getCustomData().put("Jadeite_maxhpplating", 1f);
      try {
        advance.invoke(charge.getConstructor().newInstance(), probe, 0f);
        check(retained == 0);
      } catch (InvocationTargetException ex) {
        check(retained != 0 && ex.getCause() == fired);
      }
      // Exercise the real accumulator on two owners. The null ship short-circuits the damage branch.
      check(timer.getFloat(null) == retained * .5f);
      advance.invoke(charge.getConstructor().newInstance(), null, .25f);
      advance.invoke(charge.getConstructor().newInstance(), null, .25f);
      check(timer.getFloat(null) == (retained + 1) * .5f);
      check(positions.size() == (retained + 1) * 8 && targets.size() == retained + 1);
      BattleStatics.exit();
      Global.setCombatEngine(null);
      check(field(Class.forName(BattleStatics.FSD.replace('/', '.')), "engine").get(null) == (series ? null : first));
      retained = series ? 0 : retained + 1;
      check(timer.getFloat(null) == retained * .5f);
      check(positions.size() == retained * 8 && targets.size() == retained && timers.size() == retained);
      check(rows.size() == retained * 11);
      System.out.printf("%s battle %s FSD target %s retained ARC=%d FDS=%d Vayra=%d%n", args[0], id,
          recipient == first ? "A" : "B", positions.size(), targets.size(), timers.size());
    }
  }
}
