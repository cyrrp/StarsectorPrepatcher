package com.fs.starfarer.api;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.procgen.Constellation;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.api.impl.campaign.terrain.BaseTiledTerrain;
import com.fs.starfarer.api.util.Misc;
import com.starsector.prepatcher.agent.PrepatcherConfig;
import com.starsector.prepatcher.agent.PrepatcherLog;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.WeakHashMap;

/** Nebula preprocessing caches and sample-cache throttling. */
final class StarsectorPrepatcherMapRuntime {

  /** Detach campaign roots without taking cache/state monitors or clearing in-flight objects. */
  static void campaignLifecycleReset() {
    SAMPLE_CLEAR_TIMES = new WeakHashMap<>();
    nebulaCacheSlot = new NebulaCacheSlot();
  }


  private static volatile WeakHashMap<Object, Long> SAMPLE_CLEAR_TIMES = new WeakHashMap<>();
  private static volatile NebulaCacheSlot nebulaCacheSlot = new NebulaCacheSlot();
  static volatile float cachedGridSpacing = -1f;
  static volatile float cachedGridWidth = Float.NaN;
  static volatile float cachedGridHeight = Float.NaN;

  // Map-open preprocessing caches

  @SuppressWarnings({"rawtypes", "unchecked"})
  public static void updateSystemNebulasCached(Object owner, List systemNebulas, List constellationLabels,
      List nebulaStars) {
    PrepatcherConfig c = StarsectorPrepatcherHooks.config;
    long generation = StarsectorPrepatcherCampaignCaches.campaignCacheGeneration;
    if (c == null || !c.systemNebulaCache || !StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) {
      invokeOriginalSystemNebulaBuilder(owner);
      return;
    }
    systemNebulas.clear();
    constellationLabels.clear();
    nebulaStars.clear();
    Throwable cacheFailure = null;
    try {
      SectorAPI sector = Global.getSector();
      if (sector != null) {
        NebulaCache cache = getOrBuildNebulaCache(sector, c, generation);
        if (cache != null) {
          SystemNebulaAccess access = SystemNebulaAccess.ACCESS.get(owner.getClass());
          for (int i = 0; i < cache.systemNebulaSystems.size(); i++) {
            StarSystemAPI system = cache.systemNebulaSystems.get(i);
            Object terrain = access.createNebula.invoke(null, system);
            if (!(terrain instanceof SectorEntityToken token)) {
              throw new IllegalStateException("createNebula returned " + terrain);
            }
            token.getCustomData().put("system", system);
            token.getCustomData().put("seed", Long.valueOf(cache.systemNebulaSeeds[i]));
            systemNebulas.add(terrain);
          }
          for (Constellation constellation : cache.constellations) {
            Object label = access.createConstellationLabel.invoke(null, constellation);
            if (!(label instanceof SectorEntityToken token)) {
              throw new IllegalStateException("createConstellationLabel returned " + label);
            }
            token.getCustomData().put("constellationLabel", Boolean.TRUE);
            token.getCustomData().put("constellation", constellation);
            constellationLabels.add(label);
          }
          nebulaStars.addAll(cache.nebulaStars);
          StarsectorPrepatcherMetrics.NEBULA_HITS.increment();
          return;
        }
      }
    } catch (Throwable ex) {
      cacheFailure = ex;
    }

    systemNebulas.clear();
    constellationLabels.clear();
    nebulaStars.clear();
    if (cacheFailure != null) {
      PrepatcherLog.warn("System-nebula metadata cache failed; using vanilla builder: "
          + cacheFailure.getClass().getSimpleName() + ": " + cacheFailure.getMessage());
    }
    // Never place the original call inside the compatibility catch: if game
    // or mod code throws, it must be observed after exactly one invocation.
    invokeOriginalSystemNebulaBuilder(owner);
  }
  static NebulaCache getOrBuildNebulaCache(SectorAPI sector, PrepatcherConfig c, long generation) {
    int systems = sector.getStarSystems().size();
    long now = System.nanoTime();
    NebulaCacheSlot slot = nebulaCacheSlot;
    NebulaCache current = slot.value;
    if (StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation) && nebulaCacheSlot == slot && current != null
        && current.sector.get() == sector && current.systemCount == systems
        && (c.systemNebulaMaxAgeMs <= 0 || now - current.createdAtNanos <= c.systemNebulaMaxAgeMs * 1_000_000L)) {
      return current;
    }
    synchronized (slot) {
      if (nebulaCacheSlot != slot || !StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) return null;
      current = slot.value;
      if (current != null && current.sector.get() == sector && current.systemCount == systems
          && (c.systemNebulaMaxAgeMs <= 0 || now - current.createdAtNanos <= c.systemNebulaMaxAgeMs * 1_000_000L)) {
        return current;
      }
      NebulaCache built = buildNebulaMetadata(sector, now);
      if (nebulaCacheSlot != slot || !StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) return null;
      slot.value = built;
      // A lifecycle transition may run between the pre-publication check
      // and assignment. It swaps the static slot without waiting here, so
      // this write can then reach only the detached slot. Clear it eagerly
      // and refuse the stale result if either identity check changed.
      if (nebulaCacheSlot != slot || !StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) {
        slot.value = null;
        return null;
      }
      StarsectorPrepatcherMetrics.NEBULA_MISSES.increment();
      return built;
    }
  }
  static NebulaCache buildNebulaMetadata(SectorAPI sector, long now) {
    long baseSeed = 0L;
    String seedString = sector.getSeedString();
    if (seedString != null && seedString.length() > 3) {
      baseSeed = Long.parseLong(seedString.substring(3));
    }
    Random random = Misc.getRandom(baseSeed, 10);
    ArrayList<StarSystemAPI> nebulaSystems = new ArrayList<>();
    ArrayList<Long> seeds = new ArrayList<>();
    HashSet<Constellation> constellationSet = new HashSet<>();
    ArrayList<SectorEntityToken> nebulaStars = new ArrayList<>();
    for (StarSystemAPI system : sector.getStarSystems()) {
      if (Boolean.TRUE.equals(system.hasSystemwideNebula()) && system.getAge() != null) {
        nebulaSystems.add(system);
        seeds.add(random.nextLong());
      }
      if (system.isInConstellation()) {
        Constellation constellation = system.getConstellation();
        if (constellation != null) constellationSet.add(constellation);
      }
      if (system.getType() == StarSystemGenerator.StarSystemType.NEBULA && system.getStar() != null
          && system.getStar().getSpec().isNebulaCenter()) {
        nebulaStars.add(system.getStar());
      }
    }
    long[] seedArray = new long[seeds.size()];
    for (int i = 0; i < seeds.size(); i++) seedArray[i] = seeds.get(i);
    return new NebulaCache(new WeakReference<>(sector), sector.getStarSystems().size(), now, nebulaSystems, seedArray,
        new ArrayList<>(constellationSet), nebulaStars);
  }
  static void invokeOriginalSystemNebulaBuilder(Object owner) {
    try {
      SystemNebulaOriginalAccess.ORIGINAL.get(owner.getClass()).invoke(owner);
    } catch (InvocationTargetException ex) {
      Throwable cause = ex.getCause();
      if (cause instanceof RuntimeException) throw (RuntimeException) cause;
      if (cause instanceof Error) throw (Error) cause;
      throw new RuntimeException(cause);
    } catch (ReflectiveOperationException ex) {
      throw new RuntimeException("Unable to invoke original Starsector system-nebula builder", ex);
    }
  }
  static final class SystemNebulaOriginalAccess {
    static final ClassValue<Method> ORIGINAL = new ClassValue<>() {
      @Override
      protected Method computeValue(Class<?> type) {
        try {
          Method original = StarsectorPrepatcherHooks.findDeclaredMethod(type, "smo$originalUpdateSystemNebulas");
          original.setAccessible(true);
          return original;
        } catch (ReflectiveOperationException ex) {
          throw new IllegalStateException(ex);
        }
      }
    };
  }
  static final class SystemNebulaAccess {
    static final ClassValue<SystemNebulaAccess> ACCESS = new ClassValue<>() {
      @Override
      protected SystemNebulaAccess computeValue(Class<?> type) {
        try {
          Method createNebula = type.getMethod("createNebula", StarSystemAPI.class);
          Method createConstellationLabel = type.getMethod("createConstellationLabel", Constellation.class);
          return new SystemNebulaAccess(createNebula, createConstellationLabel);
        } catch (ReflectiveOperationException ex) {
          throw new IllegalStateException(ex);
        }
      }
    };

    final Method createNebula;
    final Method createConstellationLabel;

    SystemNebulaAccess(Method createNebula, Method createConstellationLabel) {
      this.createNebula = createNebula;
      this.createConstellationLabel = createConstellationLabel;
    }
  }
  public static void forceClearSampleCacheThrottled(Object plugin) {
    if (plugin == null) return;
    PrepatcherConfig c = StarsectorPrepatcherHooks.config;
    long generation = StarsectorPrepatcherCampaignCaches.campaignCacheGeneration;
    if (c == null || !c.sampleCacheClearThrottle || !StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)
        || c.sampleCacheClearMinIntervalMs <= 0) {
      ((BaseTiledTerrain) plugin).forceClearSampleCache();
      return;
    }
    long now = System.nanoTime();
    long interval = c.sampleCacheClearMinIntervalMs * 1_000_000L;
    WeakHashMap<Object, Long> sampleClearTimes = SAMPLE_CLEAR_TIMES;
    synchronized (sampleClearTimes) {
      if (!StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) {
        // Fall through to the exact vanilla clear below.
      } else {
        Long previous = sampleClearTimes.get(plugin);
        if (StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation) && previous != null
            && now - previous < interval) {
          StarsectorPrepatcherMetrics.SAMPLE_CLEAR_SKIPS.increment();
          return;
        }
        if (StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) {
          sampleClearTimes.put(plugin, now);
          if (!StarsectorPrepatcherCampaignCaches.campaignCachesReady(generation)) {
            // Protect against a re-entrant reset from custom key code.
            sampleClearTimes.clear();
          }
        }
      }
    }
    // A generation change only disables this optional throttle. The exact
    // vanilla clear still runs, preserving all behavior and side effects.
    ((BaseTiledTerrain) plugin).forceClearSampleCache();
  }
  public static float gridSpacing() {
    PrepatcherConfig c = StarsectorPrepatcherHooks.config;
    if (c == null || !c.gridLineCap || c.gridMaxLinesPerAxis <= 0) { return c == null ? 2000f : c.gridBaseSpacing; }
    try {
      float width = Math.abs(Global.getSettings().getFloat("sectorWidth"));
      float height = Math.abs(Global.getSettings().getFloat("sectorHeight"));
      if (Float.floatToIntBits(width) == Float.floatToIntBits(cachedGridWidth)
          && Float.floatToIntBits(height) == Float.floatToIntBits(cachedGridHeight) && cachedGridSpacing > 0f) {
        return cachedGridSpacing;
      }
      float base = c.gridBaseSpacing;
      float maxDimension = Math.max(width, height);
      float lines = maxDimension / base;
      int multiplier = Math.max(1, (int) Math.ceil(lines / c.gridMaxLinesPerAxis));
      float spacing = base * multiplier;
      cachedGridWidth = width;
      cachedGridHeight = height;
      cachedGridSpacing = spacing;
      if (spacing > base) {
        PrepatcherLog
            .info("Map grid LOD: sector=" + width + "x" + height + ", spacing=" + spacing + " (base=" + base + ")");
      }
      return spacing;
    } catch (Throwable ex) {
      return c.gridBaseSpacing;
    }
  }
  static final class NebulaCacheSlot {
    volatile NebulaCache value;
  }
  static final class NebulaCache {
    final WeakReference<SectorAPI> sector;
    final int systemCount;
    final long createdAtNanos;
    final List<StarSystemAPI> systemNebulaSystems;
    final long[] systemNebulaSeeds;
    final List<Constellation> constellations;
    final List<SectorEntityToken> nebulaStars;

    NebulaCache(WeakReference<SectorAPI> sector, int systemCount, long createdAtNanos,
        List<StarSystemAPI> systemNebulaSystems, long[] systemNebulaSeeds, List<Constellation> constellations,
        List<SectorEntityToken> nebulaStars) {
      this.sector = sector;
      this.systemCount = systemCount;
      this.createdAtNanos = createdAtNanos;
      this.systemNebulaSystems = systemNebulaSystems;
      this.systemNebulaSeeds = systemNebulaSeeds;
      this.constellations = constellations;
      this.nebulaStars = nebulaStars;
    }
  }
}
