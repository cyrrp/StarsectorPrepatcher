package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.CombatEvent.Splinter;
import com.starsector.prepatcher.headless.CombatEvent.Splinter.*;
import com.fs.starfarer.api.combat.ShipAPI;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Events are consumed on the simulation thread. Resolve ship identity before publishing to a viewer. */
public final class SplinterEvents {
  private static ToIntFunction<ShipAPI> identify;
  private static volatile Consumer<Splinter> listener;

  private SplinterEvents() {}

  public static void identifyWith(ToIntFunction<ShipAPI> authority) {
    identify = authority;
  }

  public static void observe(Consumer<Splinter> observer) {
    listener = observer;
  }

  public static void hit(Map<String, Object> data, ShipAPI ship) {
    DelayedDamage.worldHit();
    var sink = listener;
    if (sink == null) return;
    // The engine assigns identity on addition, even before the first post-step enumeration.
    int source = identify.applyAsInt(ship);
    sink.accept(new Hit(source, (float) data.get("relativex"), (float) data.get("relativey"), (float) data.get("width"),
        (float) data.get("height"), (float) data.get("relativeangle"), (float) data.get("ttl")));
  }

  public static void removed(Object target, Map<?, ?> remaining) {
    var sink = listener;
    if (sink == null || target == null) return;
    // The plugin groups by ship identity. There can be several entries for one ship.
    for (var ship : remaining.values()) if (ship == target) return;
    sink.accept(new Drop(identify.applyAsInt((ShipAPI) target)));
  }
}
