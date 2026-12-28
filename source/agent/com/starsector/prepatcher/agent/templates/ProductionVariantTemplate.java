package com.starsector.prepatcher.agent.templates;

import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/** Copied into the production manager. Only JDK and game API types enter its loader. */
final class ProductionVariantTemplate {
  // A true substring contains every consecutive triple. Collisions only add candidates to the
  // original String.contains check. Keep the last slot for short queries and malformed lists.
  @SuppressWarnings("unchecked")
  private static List<String> spp$variantCandidates(SettingsAPI settings, ShipHullSpecAPI spec,
      IdentityHashMap<SettingsAPI, List<String>[]> variants) {
    var buckets = variants.get(settings);
    if (buckets == null) {
      var all = settings.getAllVariantIds();
      buckets = (List<String>[]) new List<?>[65537];
      buckets[65536] = all;
      for (String id : all) {
        if (id == null) return all;
        for (int i = 2; i < id.length(); i++) {
          int key = ((id.charAt(i - 2) * 31 + id.charAt(i - 1)) * 31 + id.charAt(i)) & 65535;
          var part = buckets[key];
          if (part == null) part = buckets[key] = new ArrayList<>();
          if (part.isEmpty() || part.get(part.size() - 1) != id) part.add(id);
        }
      }
      variants.put(settings, buckets);
    }
    List<String> result = buckets[65536];
    if (result.isEmpty()) return result;
    String hull = spec.getHullId();
    if (hull == null) return result;
    for (int i = 2; i < hull.length(); i++) {
      int key = ((hull.charAt(i - 2) * 31 + hull.charAt(i - 1)) * 31 + hull.charAt(i)) & 65535;
      var part = buckets[key];
      if (part == null) return Collections.emptyList();
      if (part.size() < result.size()) result = part;
    }
    return result;
  }
}
