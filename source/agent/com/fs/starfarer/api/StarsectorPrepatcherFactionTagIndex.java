package com.fs.starfarer.api;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Candidate positions in each ordered spec list, valid only during one faction population pass. */
public final class StarsectorPrepatcherFactionTagIndex {
  private final Map<String, Registry> registries = new HashMap<>();

  private static final class Registry {
    final List<String> ids;
    final Map<String, BitSet> tags = new HashMap<>();
    final BitSet unlocked = new BitSet();

    Registry(String kind, List<String> ids) {
      this.ids = new ArrayList<>(ids);
      SettingsAPI settings = Global.getSettings();
      for (int i = 0; i < ids.size(); i++) {
        String id = ids.get(i);
        Set<String> values = switch (kind) {
          case "hulls" -> settings.getHullSpec(id).getTags();
          case "weapons" -> settings.getWeaponSpec(id).getTags();
          case "fighters" -> settings.getFighterWingSpec(id).getTags();
          case "hullMods" -> {
            var mod = settings.getHullModSpec(id);
            if (mod.isAlwaysUnlocked()) unlocked.set(i);
            yield mod.getTags();
          }
          default -> throw new IllegalArgumentException(kind);
        };
        for (String tag : values) tags.computeIfAbsent(tag, ignored -> new BitSet()).set(i);
      }
    }
  }

  public static List<String> select(List<String> ids, List<String> tags, String kind,
      StarsectorPrepatcherFactionTagIndex index) {
    if (tags.isEmpty() || ids.isEmpty()) return Collections.emptyList();
    var registry = index.registries.get(kind);
    if (registry == null || !registry.ids.equals(ids)) {
      registry = new Registry(kind, ids);
      index.registries.put(kind, registry);
    }
    var selected = (BitSet) registry.unlocked.clone();
    for (String tag : tags) {
      var matches = registry.tags.get(tag);
      if (matches != null) selected.or(matches);
    }
    var result = new ArrayList<String>(selected.cardinality());
    for (int i = selected.nextSetBit(0); i >= 0; i = selected.nextSetBit(i + 1)) result.add(ids.get(i));
    return result;
  }

  public static Collection<String> frequency(Collection<String> ids, String tag,
      StarsectorPrepatcherFactionTagIndex index) {
    return select(new ArrayList<>(ids), Collections.singletonList(tag), "hulls", index);
  }
}
