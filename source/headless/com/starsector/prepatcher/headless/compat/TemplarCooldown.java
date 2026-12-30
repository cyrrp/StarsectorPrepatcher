package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** Templars 2.5.1. Expiration used to happen exclusively at the world draw boundary.
 * Keep the mod's clocks and removals (including its separate trueCooldown map). */
final class TemplarCooldown {
  private static final String PRIWEN = "TEM_PriwenBurst";
  private static final String ALMACE = "TEM_AlmaceBurst";
  private static final String CHARGE = "TEM_HolyCharge";
  private static final String SCHISM = "TEM_HeavySchismDrive";

  private record Timer(MethodHandle elapsed, MethodHandle clear) {
    void expire(ShipAPI ship, float seconds) {
      try {
        if ((float) elapsed.invokeExact(ship) >= seconds) clear.invokeExact(ship);
      } catch (RuntimeException | Error problem) {
        throw problem;
      } catch (Throwable problem) {
        throw new IllegalStateException("Cooldown update failed", problem);
      }
    }
  }

  // Resolve only the installed mod's own public methods, in its actual script loader.
  private static final ClassValue<Timer> TIMERS = new ClassValue<>() {
    @Override
    protected Timer computeValue(Class<?> localData) {
      Class<?> type = localData.getEnclosingClass();
      if (type == null) throw new IllegalStateException("Unexpected Templars state " + localData);
      try {
        var lookup = MethodHandles.publicLookup();
        return new Timer(lookup.findStatic(type, "cooldownTime", MethodType.methodType(float.class, ShipAPI.class)),
            lookup.findStatic(type, "removeFromCooldown", MethodType.methodType(void.class, ShipAPI.class)));
      } catch (ReflectiveOperationException e) {
        throw new IllegalStateException("Unknown Templars timer " + type, e);
      }
    }
  };

  private static void expire(CombatEngineAPI engine, ShipAPI ship, String key, float duration) {
    Object state = engine.getCustomData().get(key);
    if (state == null) return;
    String suffix = key.equals(PRIWEN) || key.equals(ALMACE) ? "Plugin" : "Stats";
    if (!state.getClass().getName().endsWith("." + key + suffix + "$LocalData"))
      throw new IllegalStateException("Unexpected combat data for " + key);
    TIMERS.get(state.getClass()).expire(ship, duration);
  }

  static void afterAdvance(CombatEngineAPI engine) {
    if (!engine.getCustomData().containsKey(PRIWEN)) return;
    for (var ship : engine.getShips()) {
      if (!ship.isAlive()) continue;
      var hull = ship.getHullSpec();
      String id = hull.getHullId();
      if (!id.startsWith("tem_")) continue;
      String parent = hull.getDParentHullId();
      if (parent != null && !parent.isEmpty()) id = parent;
      switch (id) {
        case "tem_teuton", "tem_martyr" -> expire(engine, ship, ALMACE, 9.3f);
        case "tem_boss_paladin" -> {
          expire(engine, ship, PRIWEN, 4.3f);
          expire(engine, ship, SCHISM, 15f);
        }
        default -> {
          expire(engine, ship, PRIWEN, 9.3f);
          if (id.equals("tem_paladin")) expire(engine, ship, CHARGE, 27f);
        }
      }
    }
  }
}
