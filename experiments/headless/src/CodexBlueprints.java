package com.fs.starfarer.api.campaign.impl.items;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.impl.codex.CodexDataV2;
import com.fs.starfarer.api.impl.codex.CodexEntryPlugin;
import com.fs.starfarer.api.impl.codex.CodexEntryV2;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.loading.returnsuper;
import com.fs.starfarer.loading.specs.*;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.*;
import java.util.function.*;

/**
 * One local per RC10 linkRelatedEntries invocation, including a mod's second link pass.
 * This package can prepare the stock item's protected caches without replacing its getters.
 * The public filters and all other callers continue to use Prepatcher's current implementation.
 */
public final class CodexBlueprints {
  private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
  private static final boolean INDEX = "index".equals(System.getProperty("codexLinks"));
  private final long start = CPU.getCurrentThreadCpuTime();
  private int queries, packages, indexed, catalogs, resets;
  private String fallback = "none";
  private boolean nativeList;
  private SettingsAPI provider;
  private returnsuper item;
  private Catalog<ShipHullSpecAPI> hulls;
  private Catalog<WeaponSpecAPI> weapons;
  private Catalog<FighterWingSpecAPI> wings;

  public void finish() {
    long end = CPU.getCurrentThreadCpuTime();
    if (start < 0 || end < start) throw new IllegalStateException("Missing Codex owner CPU clock");
    System.out.printf(Locale.ROOT,
        "[Codex] mode=%s cpuMs=%.3f packages=%d queries=%d indexed=%d catalogs=%d resets=%d fallback=%s%n",
        INDEX ? "index" : "engine", (end - start) / 1e6, packages, queries, indexed, catalogs, resets, fallback);
  }

  private void reset() {
    if (provider != null) resets++;
    provider = null;
    hulls = null;
    weapons = null;
    wings = null;
    item = null;
  }

  private void disable(String why) {
    fallback = why;
    nativeList = false;
    reset();
  }

  public void children(List<?> list) {
    if (INDEX) {
      nativeList = list != null && list.getClass() == ArrayList.class;
      if (!nativeList) disable("children");
    }
  }

  private static boolean entry(Object v) {
    return v instanceof CodexEntryV2
        && (v.getClass() == CodexEntryV2.class || v.getClass().getEnclosingClass() == CodexDataV2.class);
  }

  private static boolean plain(Set<?> tags) {
    return tags != null && (tags.getClass() == HashSet.class || tags.getClass() == LinkedHashSet.class);
  }

  // Only the stock item/entry classes have simple field reads here. Unknown scripts and
  // colony effects may mutate spec tags, replace the registry or re-enter the Codex.
  public void next(CodexEntryPlugin entry) {
    if (!nativeList) return;
    item = null;
    if (!entry(entry) || !(entry.getParam() instanceof returnsuper spec) || spec.getClass() != returnsuper.class
        || !plain(spec.getTags()) || spec.hasTag("colony_item")) {
      reset();
      return;
    }
    if (!spec.hasTag("package_bp")) return;
    if (!MultiBlueprintItemPlugin.class.getName().equals(spec.getPluginClass())) reset();
    else item = spec;
  }

  private static boolean reject(String kind, Object key, Object value) {
    if (Boolean.getBoolean("traceCallers")) {
      String id = key instanceof String s ? s : key == null ? "null" : key.getClass().getName();
      System.out.printf("[CodexReject] kind=%s id=%s type=%s%n", kind, id,
          value == null ? "null" : value.getClass().getName());
    }
    return false;
  }

  private static boolean nativeEntries() {
    Map<?, ?> map = CodexDataV2.ENTRIES;
    if (map == null || map.getClass() != LinkedHashMap.class) return reject("map", null, map);
    // The three catalogue families are shared across packages. The item side of
    // makeRelated is always the current caller's id, checked separately below.
    for (var pair : map.entrySet()) {
      if (!(pair.getKey() instanceof String id)) return reject("key", pair.getKey(), pair.getValue());
      if (!(id.startsWith("codex_hull_") || id.startsWith("codex_weapon_") || id.startsWith("codex_fighter_")))
        continue;
      if (!entry(pair.getValue())) return reject("entry", id, pair.getValue());
      var related = ((CodexEntryV2) pair.getValue()).getRelatedEntryIds();
      if (!plain(related)) return reject("related", id, related);
    }
    return true;
  }

  // Runs immediately before each original virtual call. Keep the order of the three
  // lookups, including intervening calls to makeRelated and any existing plugin cache.
  public void prepare(MultiBlueprintItemPlugin p, int family, CodexEntryPlugin caller) {
    if (family == 0) packages++;
    queries++;
    if (item == null) return;
    var settings = Global.getSettings();
    if (p.getClass() != MultiBlueprintItemPlugin.class || p.spec != item || p.tags == null
        || p.tags.getClass() != LinkedHashSet.class || !entry(caller) || caller.getId() == null
        || !caller.getId().startsWith("codex_item_")) {
      reset();
      return;
    }
    if (provider != settings || provider == null) {
      if (provider != null || settings == null || settings.getClass().getClassLoader() != getClass().getClassLoader()
          || !settings.getClass().getName().equals("com.fs.starfarer.settings.StarfarerSettings$1")) {
        disable("settings");
        return;
      }
      if (!nativeEntries()) {
        disable("entries");
        return;
      }
      provider = settings;
    }
    // A mod can replace just the map value, leaving a stock child in the list.
    // In that case the original makeRelated may invoke arbitrary callbacks.
    if (CodexDataV2.ENTRIES.get(caller.getId()) != caller || !plain(caller.getRelatedEntryIds())) {
      reset();
      return;
    }
    switch (family) {
      case 0 -> {
        if (p.cachedShips != null) return;
        if (hulls == null)
          hulls = new Catalog<>(settings.getAllShipHullSpecs(), ShipHullSpecAPI::getTags, ShipHullSpecAPI::hasTag,
              ShipHullSpecAPI::getHullId, (a, b) -> b.getHullSize().ordinal() - a.getHullSize().ordinal());
        p.cachedShips = hulls.ids(p.tags, true);
      }
      case 1 -> {
        if (p.cachedFighters != null) return;
        if (wings == null) wings = new Catalog<>(settings.getAllFighterWingSpecs(), FighterWingSpecAPI::getTags,
            FighterWingSpecAPI::hasTag, FighterWingSpecAPI::getId, null);
        p.cachedFighters = wings.ids(p.tags, false);
      }
      case 2 -> {
        if (p.cachedWeapons != null) return;
        if (weapons == null) weapons = new Catalog<>(settings.getAllWeaponSpecs(), WeaponSpecAPI::getTags,
            WeaponSpecAPI::hasTag, WeaponSpecAPI::getWeaponId, (a, b) -> b.getSize().ordinal() - a.getSize().ordinal());
        p.cachedWeapons = weapons.ids(p.tags, false);
      }
      default -> throw new AssertionError(family);
    }
  }

  private final class Catalog<T> {
    final List<T> specs;
    final BiPredicate<T, String> has;
    final Function<T, String> id;
    final Comparator<T> order;
    final Map<String, List<T>> byTag = new HashMap<>();

    Catalog(List<T> specs, Function<T, Set<String>> tags, BiPredicate<T, String> has, Function<T, String> id,
        Comparator<T> order) {
      catalogs++;
      this.specs = specs;
      this.has = has;
      this.id = id;
      this.order = order;
      for (T spec : specs) {
        Class<?> type = spec == null ? null : spec.getClass();
        if (type != O00o.class && type != FighterWingSpec.class && type != BaseWeaponSpec.class && type != C.class
            && type != N.class || !plain(tags.apply(spec))) {
          // Finish this one query on its original list without querying the provider twice.
          disable("spec");
          return;
        }
        for (Object value : tags.apply(spec))
          if (value instanceof String tag) byTag.computeIfAbsent(tag, ignored -> new ArrayList<>()).add(spec);
      }
    }

    List<String> ids(Set<String> query, boolean emptyMeansNone) {
      // RC10 clears only the hull list for a package with no tags.
      if (query.isEmpty() && emptyMeansNone) return new ArrayList<>();
      List<T> candidates = specs;
      if (nativeList) {
        indexed++;
        for (String tag : query) if (!tag.startsWith("!")) {
          var group = byTag.get(tag);
          if (group == null) return new ArrayList<>();
          if (group.size() < candidates.size()) candidates = group;
        }
      }
      var matches = new ArrayList<T>();
      outer : for (T spec : candidates) {
        for (String tag : query) {
          boolean exclude = tag.startsWith("!");
          if (exclude == has.test(spec, exclude ? tag.substring(1) : tag)) continue outer;
        }
        matches.add(spec);
      }
      if (order != null) matches.sort(order);
      var result = new ArrayList<String>(matches.size());
      for (var match : matches) result.add(id.apply(match));
      return result;
    }
  }
}
