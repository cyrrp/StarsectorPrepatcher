package com.fs.starfarer.api;

import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import java.lang.invoke.MethodHandle;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** One ship-render pass. Do not look past the first usable match: a later variant may throw. */
public final class StarsectorPrepatcherShipVariants {
  private SettingsAPI owner;
  private List<String> ids;
  private Iterator<String> remaining;
  private final Map<String, String> first = new HashMap<>();
  private Map<String, String> aliases;

  public static String find(ShipHullSpecAPI hull, StarsectorPrepatcherShipVariants pass, MethodHandle original)
      throws Throwable {
    // AshLib may pass a null base hull. Its ordinary exception is caught by populateShip.
    if (hull == null) return (String) original.invokeExact(hull);
    try {
      return pass.find(hull);
    } catch (Exception failure) {
      // The next ship must see the same failure or a repaired registry, never skip the failing id.
      pass.remaining = null;
      throw failure;
    }
  }

  private String find(ShipHullSpecAPI hull) {
    var settings = Global.getSettings();
    if (remaining == null || owner != settings) {
      owner = settings;
      ids = settings.getAllVariantIds();
      remaining = ids.iterator();
      first.clear();
      aliases = null;
    }
    String wanted = hull.getHullId();
    if (!first.containsKey(wanted)) {
      while (remaining.hasNext()) {
        String id = remaining.next();
        var variant = settings.getVariant(id);
        if (variant.getVariantFilePath() == null) continue;
        String actual = Objects.requireNonNull(variant.getHullSpec().getHullId());
        if (!first.containsKey(actual)) first.put(actual, id);
        if (actual.equals(wanted)) break;
      }
    }
    String match = first.get(wanted);
    if (match != null) return match;

    // The second scan ignores file paths and preserves the spelling of the first matching id.
    if (aliases == null) {
      aliases = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
      for (String id : ids)
        if (id != null && id.regionMatches(true, id.length() - 5, "_Hull", 0, 5)) aliases.putIfAbsent(id, id);
    }
    return aliases.get(wanted + "_Hull");
  }
}
