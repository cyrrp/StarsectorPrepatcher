package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import com.fs.starfarer.api.combat.DamagingProjectileAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.BallisticProjectile;
import com.fs.starfarer.combat.entities.DamagingExplosion;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.MovingRay;
import com.fs.starfarer.loading.specs.D;
import com.fs.starfarer.loading.specs.O00o;
import com.fs.starfarer.loading.specs.h;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Reject a projectile loop only when every iteration would take its pure no-match branch. */
public class ProjectileScan implements ClassFileTransformer {
  // These advance(F,List)V methods have work outside the scan. The audited bytes
  // also include yrxp's four private resolvers, which return on any other ID.
  // In particular its IntervalUtil.advance is dominated by the railgun ID check.
  // Never generalize this to loops that tick timers even for unrelated shots.
  private record Loop(int bit, String digest) {
  }
  private static final int MAPPED = 0, FM = 1, GL = 2, ICE = 4, YRXP = 8, PLSP = 16, CHAFF = 32;
  private static final Map<String, Loop> LOOPS = Map.ofEntries(
      Map.entry("data/utils/FM_ProjectEffect",
          new Loop(FM, "2318d14665e6bf9356c4c7c7ac929d31b7ac163b429868818583d874188d2fca")),
      Map.entry("data/scripts/plugin/GL_WeaponPlugin",
          new Loop(GL, "694e824d5db5d33eddcf6eec3b3721bf4f7e4400902256695afb28b6328f56df")),
      Map.entry("data/scripts/plugins/SUN_ICE_ProjectilePlugin",
          new Loop(ICE, "b126b05db1214ef45bfd0e0f81a63dd3b9882bdfc61ef94b935b2ab041628212")),
      Map.entry("data/scripts/everyframe/yrxp_SplitterWeaponPlugin",
          new Loop(YRXP, "c01e2de096dbe4ab8dd894e2070a12179add73800fad163fb27e01cc9f5167eb")),
      Map.entry("data/scripts/plugin/PLSP_WeaponPlugin",
          new Loop(PLSP, "5d5fbdbf64767904e8a8273a6b00f2029ad54803eb667befef58b35c28a4a0d9")),
      Map.entry("data/scripts/plugins/KadurProjHandlerPlugin",
          new Loop(MAPPED, "9934fb02eba30f74ff6b776e392293e0c2560fff575a15dc64bcb502895ffb7d")),
      Map.entry("data/scripts/plugins/VayraProjHandlerPlugin",
          new Loop(MAPPED, "2603e68dd65c906a09bdafc8b1f8e1ea6bb01566b585aedce2eb829c9b72f88b")),
      Map.entry("data/scripts/everyframe/bbplus_BurstQuakePlugin",
          new Loop(MAPPED, "e6b2a8757909a232b29a072fdd37ac149b2161adba2d45396f64e1b99fc9790d")),
      Map.entry("data/scripts/RavonCombatHandler",
          new Loop(MAPPED, "4f6457169458712c9f2a1e40ec9125036471b20329773f7751a195634b26eff5")),
      Map.entry("data/scripts/tania_CombatPlugin",
          new Loop(MAPPED, "5af6482c2ecce62d46b83297d7e1f5c9c53cb16806186127872945c7626ddc59")),
      Map.entry("data/scripts/plugins/VayraElectroChaffAndJunkjetPlugin",
          new Loop(CHAFF, "ea61619c053eb541b820f3df7c58bf4ce518d3e2a2574a9735f0c69ef6a4b0e0")));
  private static final ClassDesc HERE = ProjectileScan.class.describeConstable().orElseThrow();
  private static volatile Battle current;
  private static volatile ProjectileScan registered;
  private static volatile Throwable failure;

  static boolean projectiles(InvokeInstruction i) {
    return i.opcode() == Opcode.INVOKEINTERFACE
        && i.owner().name().equalsString("com/fs/starfarer/api/combat/CombatEngineAPI")
        && i.name().equalsString("getProjectiles") && i.type().equalsString("()Ljava/util/List;");
  }

  /** Install before the other mod adapters and Prepatcher. */
  public static void register(Instrumentation inst) {
    register(inst, new ProjectileScan());
  }

  static void register(Instrumentation inst, ProjectileScan adapter) {
    inst.addTransformer(adapter);
    registered = adapter;
  }

  public static void start() {
    var adapter = registered;
    if (adapter == null) return;
    if (current != null) throw new IllegalStateException("Overlapping projectile scans");
    current = new Battle(adapter.counters());
  }

  public static void finish() {
    var scan = current;
    current = null;
    if (scan != null && scan.stats != null) registered.report(scan.stats);
    check();
  }

  Stats counters() {
    return null;
  }

  void report(Stats stats) {}

  void record(String name, String unknownHash) {}

  public static void check() {
    if (failure != null) throw new IllegalStateException("Projectile scan installation failed", failure);
  }

  static final class Stats {
    long calls, skipped, rowsSkipped, scans, unsupported, missileReads;
  }

  private static final class Battle {
    final Stats stats;

    Battle(Stats stats) {
      this.stats = stats;
    }

    private final Thread owner = Thread.currentThread();
    private final ArrayList<Object> snapshot = new ArrayList<>();
    private final HashSet<String> ids = new HashSet<>();
    private final ArrayList<Missile> missiles = new ArrayList<>();
    private int matches;
    private int rejectedIndex = -1;
    private Object rejected;

    // GL, ICE and PLSP also check membership, elapsed time, source or location.
    // In RC10 these reads precede the first matching branch without writes. Each
    // stock entity already received its identity hash on ObjectRepository.add.
    // GL also handles three placeholder IDs. False positives run the original loop.
    private static int mask(String id) {
      if (id == null) return -1;
      if (id.startsWith("FM_")) return FM;
      if (id.startsWith("GL_") || id.startsWith("your_proj_id_")) return GL;
      if (id.startsWith("sun_ice_")) return ICE;
      if (id.startsWith("yrxp_")) return YRXP;
      if (id.startsWith("PLSP_")) return PLSP;
      if (id.equals("vayra_electrochaff") || id.equals("vayra_junkjet_missile")) return CHAFF;
      return 0;
    }

    // Exact RC10 rays and ballistic shots have identity equality and constructor-only
    // specs with constructor-only IDs. Missile IDs come from mutable hulls.
    private int scan(List<?> rows) {
      if (stats != null) stats.scans++;
      ids.clear();
      missiles.clear();
      rejectedIndex = -1;
      rejected = null;
      snapshot.clear();
      int result = 0;
      D previous = null;
      for (int i = 0, n = rows.size(); i < n; i++) {
        Object value = rows.get(i);
        if (value == null) return unsupported(i, null);
        if (value.getClass() == Missile.class) {
          missiles.add((Missile) value);
          snapshot.add(value);
          continue;
        }
        // Exact DamagingExplosion.getProjectileSpecId always returns null. A mutable
        // PROJ_IDS map can contain that key, unlike the fixed prefix checks.
        if (value.getClass() == DamagingExplosion.class) {
          ids.add(null);
          snapshot.add(value);
          continue;
        }
        if (value.getClass() != MovingRay.class && value.getClass() != BallisticProjectile.class)
          return unsupported(i, value);
        var spec = ((DamagingProjectileAPI) value).getProjectileSpec();
        if (spec == null || spec.getClass() != D.class) return unsupported(i, value);
        if (spec != previous) {
          previous = (D) spec;
          String id = previous.getId();
          if (id == null) return unsupported(i, value);
          if (ids.add(id)) result |= mask(id);
        }
        snapshot.add(value);
      }
      return result;
    }

    // Missile IDs come from mutable hulls. Read these again at every loop, even if
    // all list entries are identical. Never dispatch into a mod's getters.
    private boolean noMissileMatch(int bit, Map<?, ?> wanted) {
      for (int i = 0; i < missiles.size(); i++) {
        if (stats != null) stats.missileReads++;
        var spec = missiles.get(i).getSpec();
        if (spec == null || spec.getClass() != h.class) return false;
        var hull = spec.getHullSpec();
        if (hull == null || hull.getClass() != O00o.class) return false;
        String id = hull.getHullId();
        if (wanted != null ? wanted.containsKey(id) : (mask(id) & bit) != 0) return false;
      }
      return true;
    }

    private int unsupported(int index, Object value) {
      missiles.clear();
      rejectedIndex = index;
      rejected = value;
      if (stats != null) stats.unsupported++;
      snapshot.clear();
      return -1;
    }
  }

  public static List<?> filtered(Object engine, List<?> rows, int bit) {
    return filter(engine, rows, bit, null);
  }

  // Query the live map, including null keys. A custom map may run callbacks.
  public static List<?> filtered(Object engine, List<?> rows, Map<?, ?> wanted) {
    if (wanted == null || wanted.getClass() != HashMap.class) return rows;
    return filter(engine, rows, MAPPED, wanted);
  }

  private static List<?> filter(Object engine, List<?> rows, int bit, Map<?, ?> wanted) {
    var active = current;
    if (active == null || active.owner != Thread.currentThread() || rows == null || rows.getClass() != ArrayList.class
        || rows.size() < 8 || bit != FM && (engine == null || engine.getClass() != CombatEngine.class))
      return rows;
    var stats = active.stats;
    if (stats != null) stats.calls++;
    // A single unknown object forces all original loops to run. Avoid
    // repeating the supported prefix in each one while the object stays put.
    int index = active.rejectedIndex;
    if (index >= 0 && index < rows.size() && rows.get(index) == active.rejected) {
      if (stats != null) stats.unsupported++;
      return rows;
    }
    // Test the whole sequence, including set() and remove+add between plugins.
    // Our snapshot is the left operand, so no mod's equals is ever invoked.
    if (!active.snapshot.equals(rows)) active.matches = active.scan(rows);
    if (active.matches == -1 || (active.matches & bit) != 0) return rows;
    if (wanted != null) for (String id : active.ids) if (wanted.containsKey(id)) return rows;
    if (!active.noMissileMatch(bit, wanted)) return rows;
    if (stats != null) {
      stats.skipped++;
      stats.rowsSkipped += rows.size();
    }
    return List.of();
  }

  @Override
  public final byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (name == null || previous != null) return null;
    var loop = LOOPS.get(name);
    if (loop == null && (loader == null || !ProjectileScanLoop.candidate(input))) return null;
    try {
      var hash = loop == null ? null : HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (loop != null && !hash.equals(loop.digest)) {
        record(name, hash);
        return null;
      }
      var cf = ScriptHierarchy.reader(loader);
      var model = cf.parse(input);
      String field = loop == null ? ProjectileScanLoop.field(model) : "PROJ_IDS";
      if (field == null) return null;
      int bit = loop == null ? MAPPED : loop.bit;
      int[] sites = {0};
      var arg = bit == MAPPED ? "Ljava/util/Map;" : "I";
      var desc = MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/util/List;" + arg + ")Ljava/util/List;");
      var out = cf.transformClass(model,
          ClassTransform.transformingMethodBodies(
              m -> m.methodName().equalsString("advance") && m.methodType().equalsString("(FLjava/util/List;)V"),
              (b, e) -> {
                if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE) {
                  if (bit == FM && sites[0] == 0 && i.owner().asInternalName().equals("java/util/List")
                      && i.name().equalsString("iterator") && i.type().equalsString("()Ljava/util/Iterator;")) {
                    // FM exposes ProjectsThisFrame. Leave the live list in that static field.
                    b.aconst_null().swap().loadConstant(bit).invokestatic(HERE, "filtered", desc);
                    sites[0]++;
                  } else if (bit != FM && sites[0] == 0 && projectiles(i)) {
                    // Only the first call. The nested Tania loop ticks a timer for every row.
                    b.dup().with(i);
                    if (bit == MAPPED)
                      b.getstatic(ClassDesc.ofInternalName(name), field, ClassDesc.of("java.util.Map"));
                    else b.loadConstant(bit);
                    b.invokestatic(HERE, "filtered", desc);
                    sites[0]++;
                    return;
                  }
                }
                b.with(e);
              }));
      if (sites[0] != 1) throw new IllegalStateException("Unexpected projectile loop in " + name);
      record(name, null);
      return out;
    } catch (Exception | LinkageError error) {
      failure = error;
      return null;
    }
  }
}
