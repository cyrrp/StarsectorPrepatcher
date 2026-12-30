package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;

/** Division AI 1.3 normally gets one more chance to process deployments after the engine tick.
 * Run its existing wave logic before committing the tick, without installing or calling a renderer. */
public final class DivisionWaves {
  private static final boolean REQUIRE = Boolean.getBoolean("divisionProbe");
  private static final boolean TRACE = REQUIRE || Boolean.getBoolean("traceState");
  private static int ticks, seen, active, changed, added, maxMarked;
  private static Access access;

  public static void reset() {
    ticks = seen = active = changed = added = maxMarked = 0;
    access = null;
  }

  private static Field field(Class<?> owner, String name) throws ReflectiveOperationException {
    var f = owner.getDeclaredField(name);
    f.setAccessible(true);
    return f;
  }

  private static final class Access {
    final Field engine, initialized, previous, marked;
    final Field[] groups;
    final Method real, intercept, fingerprint;

    Access(Class<?> type) throws ReflectiveOperationException {
      if (!type.getName().equals("divisionai.DivisionAICombatPlugin"))
        throw new IllegalStateException("Unknown Division AI plugin " + type);
      engine = field(type, "engine");
      initialized = field(type, "initializedBattle");
      var evaluator = Class.forName("divisionai.BattlefieldFirepowerEvaluator", false, type.getClassLoader());
      real = evaluator.getMethod("isRealCombatEngine", CombatEngineAPI.class);
      intercept = type.getDeclaredMethod("interceptNewlyDeployedWaves", float.class);
      intercept.setAccessible(true);
      previous = field(type, "lastInterceptWaveHullFingerprint");
      groups = new Field[]{field(type, "playerGroup"), field(type, "alliedAiGroup"), field(type, "enemyGroup")};
      marked = field(groups[0].getType(), "formationSpawnHijackedShipIds");
      fingerprint = type.getDeclaredMethod("computeLiveCombatHullFingerprint", CombatEngineAPI.class);
      fingerprint.setAccessible(true);
    }

    int count(Object owner) throws ReflectiveOperationException {
      int n = 0;
      for (var field : groups) {
        Object group = field.get(owner);
        if (group != null) n += ((Set<?>) marked.get(group)).size();
      }
      return n;
    }
  }

  static void afterAdvance(CombatEngineAPI engine) throws ReflectiveOperationException {
    ticks++;
    Object plugin = engine.getCustomData().get("divisionai_active_plugin");
    if (plugin == null) return;
    seen++;
    if (access == null || access.engine.getDeclaringClass() != plugin.getClass())
      access = new Access(plugin.getClass());
    if (access.engine.get(plugin) != engine) throw new IllegalStateException("Stale Division AI instance");
    if (!access.initialized.getBoolean(plugin) || engine.isCombatOver() || !(boolean) access.real.invoke(null, engine))
      return;
    active++;
    int prior = TRACE ? access.previous.getInt(plugin) : 0;
    int marked = TRACE ? access.count(plugin) : 0;
    // The mod flushes pending adds (subject to its own sim-time throttle) BEFORE its
    // fingerprint test. Even a matching fingerprint here cannot rule out a late arrival.
    access.intercept.invoke(plugin, engine.getTotalElapsedTime(false));
    if (!TRACE) return;
    int current = access.previous.getInt(plugin);
    int now = access.count(plugin);
    maxMarked = Math.max(now, maxMarked);
    if (current != (int) access.fingerprint.invoke(null, engine))
      throw new IllegalStateException("Division AI missed live hulls at tick " + ticks);
    if (now > marked) added += now - marked;
    if (prior != current && ++changed <= 10)
      System.out.printf("[Probe] Division wave check tick=%d marked=%d->%d%n", ticks, marked, now);
  }

  public static void report() {
    if (!TRACE || !REQUIRE && seen == 0) return;
    System.out.printf("[Probe] Division AI ticks=%d seen=%d active=%d changed=%d lateMarks=%d maxMarked=%d%n", ticks,
        seen, active, changed, added, maxMarked);
    if (REQUIRE && (active == 0 || seen != ticks))
      throw new IllegalStateException("Division AI tick coverage not established");
  }

  /**
   * The next init otherwise asks the destroyed engine for six fleet managers to log the
   * preceding battle. RC10 would allocate them, consuming the next mission's IDs and timers.
   * Let the plugin finish its own pending summary while the fleet still exists.
   */
  public static void finish(CombatEngineAPI ending) throws ReflectiveOperationException {
    if (access == null) return;
    var type = access.engine.getDeclaringClass();
    var pending = field(type, "pendingSummaryInstance");
    var owner = pending.get(null);
    if (owner == null) return;
    if (ending == null || access.engine.get(owner) != ending)
      throw new IllegalStateException("Foreign Division AI summary");
    type.getMethod("flushPendingBattleSummaryIfNeeded").invoke(null);
    if (pending.get(null) != null) throw new IllegalStateException("Division AI summary still pending");
  }
}
