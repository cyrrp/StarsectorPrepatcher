package com.fs.starfarer.api;

import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.loading.*;
import java.util.*;

/** One GraphicsLib pass. Bucket membership and order are stable, tag reads remain live. */
public final class StarsectorPrepatcherPreload {
  private SettingsAPI provider;
  private Map<String, List<Object>> wings, missiles;

  private StarsectorPrepatcherPreload() {}
  public static Object create() {
    return StarsectorPrepatcherDocuments.sources() == null ? null : new StarsectorPrepatcherPreload();
  }

  public static List<?> wings(Object api, String id, Object pass) {
    return select((SettingsAPI) api, id, pass, true);
  }
  public static List<?> missiles(Object api, String id, Object pass) {
    return select((SettingsAPI) api, id, pass, false);
  }

  private static List<?> select(SettingsAPI api, String id, Object pass, boolean wing) {
    var p = (StarsectorPrepatcherPreload) pass;
    if (p == null) return wing ? api.getAllFighterWingSpecs() : api.getActuallyAllWeaponSpecs();
    if (p.provider != api) {
      p.provider = api;
      p.wings = p.missiles = null;
    }
    var byHull = wing ? p.wings : p.missiles;
    if (byHull == null) {
      List<?> values = wing ? api.getAllFighterWingSpecs() : api.getActuallyAllWeaponSpecs();
      byHull = new HashMap<>();
      try {
        for (Object value : values) {
          ShipHullSpecAPI hull;
          if (wing) {
            var variant = ((FighterWingSpecAPI) value).getVariant();
            if (variant == null) continue;
            hull = variant.getHullSpec();
          } else {
            var projectile = ((WeaponSpecAPI) value).getProjectileSpec();
            if (!(projectile instanceof MissileSpecAPI missile)) continue;
            hull = missile.getHullSpec();
          }
          if (hull == null) continue;
          String key = Objects.requireNonNull(hull.getHullId());
          byHull.computeIfAbsent(key, k -> new ArrayList<>(1)).add(value);
        }
      } catch (RuntimeException malformed) {
        // The original loop may exit before it reaches a malformed late spec.
        return values;
      }
      if (wing) p.wings = byHull;
      else p.missiles = byHull;
    }
    return byHull.getOrDefault(id, List.of());
  }
}
