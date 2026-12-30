import com.starsector.prepatcher.headless.compat.ModRandom;
import com.starsector.prepatcher.headless.core.CombatRandom;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.util.IntervalUtil;
import java.lang.constant.ClassDesc;
import java.lang.instrument.Instrumentation;
import java.util.List;
import java.util.UUID;

/** One headless battle on its owning thread. No effect during loading or on background threads. */
public final class SimulationRandom extends ModRandom {
  private static final Domain[] DOMAINS = Domain.values();
  private int traceTick;
  private String intervalCaller;
  static final int TRACE_LIMIT = Integer.getInteger("traceRng", 0);
  static final int TRACE_TIMERS = Math.min(12, TRACE_LIMIT);
  static final boolean TRACE_STREAMS = Boolean.getBoolean("traceStreams");
  static final boolean ENCOUNTER = Boolean.getBoolean("encounter") && Boolean.getBoolean("worldStreams");
  private static final boolean DEFER_ARCS = Boolean.getBoolean("deferArcs");
  private static int arcBuilds;
  private static int setupIndex;
  private SetupTrace setup;
  private final java.util.TreeMap<String, long[]> weaponCalls = TRACE_LIMIT > 0 ? new java.util.TreeMap<>() : null;
  private String previousWeapon;
  private long[] weaponCounter;

  private SimulationRandom(long seed) {
    super(seed);
  }

  public static void register(Instrumentation inst) {
    register(inst, null);
  }

  static void register(Instrumentation inst, ClassDesc campaignOwner) {
    SimulationRandomCalls.INSTANCE.register(inst, campaignOwner);
  }

  /** Called once with the ordered ScriptStore JARs, before loading their classes. */
  public static void resources(List<String> jars) throws java.io.IOException {
    SimulationRandomCalls.INSTANCE.resources(jars);
  }

  public static synchronized void start(long seed) {
    SimulationRandomCalls.INSTANCE.check();
    var battle = new SimulationRandom(seed);
    begin(battle);
    if (DEFER_ARCS) deferArcs();
    if (TRACE_LIMIT > 0) battle.setup = new SetupTrace(++setupIndex, seed);
  }

  public static boolean buildArc() {
    if (active()) arcBuilds++;
    return CombatRandom.buildArc();
  }

  static void reportArcs() {
    SimulationRandomCalls.INSTANCE.check();
    if (SimulationRandomCalls.arcInstalled)
      System.out.printf("[Probe] arc geometry deferred=%s builds=%d%n", DEFER_ARCS, arcBuilds);
  }

  private static SimulationRandom requireOwner() {
    return (SimulationRandom) owner();
  }

  /** Count and rolling digest per stream. STINGER counts raw rolls, FSD_SURROUND counts warheads. */
  static void dump(int tick) {
    var battle = requireOwner();
    if (battle.setup != null) {
      battle.setup.finish(tick);
      battle.setup = null;
    }
    battle.traceTick = tick + 1;
    var line = new StringBuilder("[Streams] tick=").append(tick);
    if (battle.surroundWarheads != 0) line.append(" FSD_SURROUND=").append(battle.surroundWarheads).append('/')
        .append(Long.toHexString(battle.surroundDigest));
    if (battle.stingerDraws != 0)
      line.append(" STINGER=").append(battle.stingerDraws).append('/').append(Long.toHexString(battle.stingerDigest));
    for (int i = 0; i < battle.streams.length; i++) {
      SimulationRandomStream stream = battle.streams[i];
      if (stream.calls() != 0) line.append(' ').append(battle.name(i)).append('=').append(stream.calls()).append('/')
          .append(Long.toHexString(stream.digest()));
    }
    System.out.println(line);
    if (battle.weaponCalls != null && tick <= TRACE_LIMIT) {
      battle.weaponCalls.forEach((site, count) -> {
        if (count[0] != 0) System.out.println("[WeaponRng] tick=" + tick + " doubles=" + count[0] + " caller=" + site);
        count[0] = 0;
      });
    }
  }

  /** Diagnostic only. No stack walks after the initial state is committed. */
  private static final class SetupTrace {
    private final StackWalker walker = StackWalker.getInstance();
    private final java.util.Map<String, long[]> totals = new java.util.LinkedHashMap<>();
    private final String prefix;

    SetupTrace(int index, long seed) {
      prefix = "[SetupRng] index=" + index + " seed=" + seed;
    }

    void record(String stream, long draws) {
      var path = walker.walk(s -> s.skip(2).limit(9)
          .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
      var count = totals.computeIfAbsent(stream + " caller=" + path, unused -> new long[2]);
      count[0]++;
      count[1] += draws;
    }

    void finish(int tick) {
      totals.forEach(
          (key, count) -> System.out.println(prefix + " calls=" + count[0] + " draws=" + count[1] + " stream=" + key));
      System.out.println(prefix + " end tick=" + tick);
    }
  }

  // Trace only simulation steps. Initial setup alone may precompute thousands of effects.
  public static void traceModSeed(String site) {
    if (!active()) return;
    var battle = requireOwner();
    if (battle.traceTick == 0) return;
    long draws = battle.streams[DOMAINS.length + Domain.MOD.ordinal()].calls();
    System.out.println("[ModSeed] tick=" + battle.traceTick + " draw=" + (draws + 1) + " caller=" + site);
  }

  public static void weaponDraw(String site) {
    if (!active()) return;
    var battle = requireOwner();
    if (battle.traceTick > TRACE_LIMIT) return;
    if (!site.equals(battle.previousWeapon)) {
      battle.previousWeapon = site;
      battle.weaponCounter = battle.weaponCalls.computeIfAbsent(site, k -> new long[1]);
    }
    battle.weaponCounter[0]++;
  }

  // Sample the start and the last 12 traced steps, so a late divergence needs no full call log.
  private boolean traceTimers() {
    return traceTick <= TRACE_TIMERS || traceTick <= TRACE_LIMIT && traceTick > TRACE_LIMIT - TRACE_TIMERS;
  }

  // No object identity, call stack or extra RNG reads.
  public static void intervalCaller(String caller) {
    var battle = (SimulationRandom) local();
    if (battle != null && battle.traceTimers()) battle.intervalCaller = caller;
  }

  public static void intervalDraw(float min, float max, float duration, float elapsed, String method) {
    if (!active()) return;
    var battle = requireOwner();
    if (!battle.traceTimers()) return;
    long index = battle.streams[Domain.TIMER.ordinal()].calls() / 2 + 1;
    System.out.println("[Timer] tick=" + battle.traceTick + " draw=" + index + " " + method + " " + min + " " + max
        + " " + duration + " " + elapsed + " caller=" + battle.intervalCaller);
  }

  public static synchronized void report() {
    var battle = requireOwner();
    try {
      if (!active()) return; // finish() rejects an unbalanced pause and releases the session.
      SimulationRandomCalls.INSTANCE.check();
      var usage = new StringBuilder();
      for (int i = 0; i < battle.streams.length; i++) {
        SimulationRandomStream s = battle.streams[i];
        if (s.calls() != 0) usage.append(' ').append(battle.name(i)).append('=').append(s.calls());
      }
      if (battle.stingerDraws != 0) usage.append(" STINGER=").append(battle.stingerDraws);
      System.out.printf("[Probe] RNG v18 seed=%d fingerprint=%016x classes=%d draws%s%n", battle.seed, fingerprint(),
          SimulationRandomCalls.classes.get(), usage);
    } finally {
      finish();
    }
  }

  @Override
  protected IntervalUtil newQueueClock(IntervalUtil original) {
    if (TRACE_TIMERS > 0) intervalCaller("arc/plugin/RunnableQueuePlugin.advance@clock/<init>");
    try {
      return super.newQueueClock(original);
    } finally {
      if (TRACE_TIMERS > 0) intervalCaller(null);
    }
  }

  public static double engineGlowPhase() {
    if (TRACE_LIMIT > 0 && active()) return draw(glowSlot());
    return CombatRandom.engineGlowPhase();
  }

  public static double draw(int slot) {
    if (TRACE_LIMIT > 0 && (slot == Domain.TIMER.ordinal() || slot == Domain.ENGINE.ordinal()) && active()) {
      var battle = requireOwner();
      if (battle.setup != null) battle.setup.record(battle.name(slot), 2);
    }
    return CombatRandom.draw(slot);
  }

  public static void shuffle(List<?> list, int slot) {
    if (TRACE_LIMIT > 0 && slot == Domain.MOD.ordinal() && active()) {
      var battle = requireOwner();
      var source = battle.streams[2 * DOMAINS.length + slot];
      long start = source.calls();
      CombatRandom.shuffle(list, slot);
      if (battle.setup != null) battle.setup.record("MOD.shuffle", source.calls() - start);
    } else CombatRandom.shuffle(list, slot);
  }

  public static long nextSeed(int slot) {
    if (TRACE_LIMIT > 0) {
      var battle = requireOwner();
      if (battle.setup != null && slot == Domain.MOD.ordinal()) battle.setup.record("MOD.seed", 2);
      if (slot == Domain.RENDER.ordinal() && battle.traceTick <= TRACE_LIMIT) {
        var source = battle.streams[DOMAINS.length + slot];
        var origin = StackWalker.getInstance().walk(s -> s.skip(1).limit(10)
            .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
        System.out.printf("[VisualSeed] tick=%d draw=%d caller=%s%n", battle.traceTick, source.calls() / 2 + 1, origin);
      }
    }
    return CombatRandom.nextSeed(slot);
  }

  public static long gameSeed(long original, int slot) {
    if (TRACE_LIMIT > 0 && active()) return nextSeed(slot);
    return CombatRandom.gameSeed(original, slot);
  }

  public static UUID gameId() {
    if (TRACE_LIMIT > 0 && active()) {
      var battle = requireOwner();
      if (battle.setup != null) battle.setup.record("ID", 4);
    }
    return CombatRandom.gameId();
  }
}
