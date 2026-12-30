import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.util.IntervalUtil;
import java.lang.instrument.Instrumentation;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** One headless battle on its owning thread. No effect during loading or on background threads. */
public final class SimulationRandom {
  enum Domain {
    ENGINE, AI, WEAPON, TIMER, PICKER, RENDER, MOD, MOD_AI, MOD_WEAPON, MOD_FX, CHATTER, ARC, SMOKE, DESTRUCTION, LAZY, TRACKER, VENT, STEERING, ID, TRAIL, OVERLOAD, SPLINTER_ARC, SPLINTER_MUZZLE, MINE, SHARD, SIGN, SHIP_EXPLOSION, STAKE_ARC, SHARD_FX, RIFT_OFFSET, HULL_SPLIT, ARC_ENDPOINT, ARC_GEOMETRY, EXCELSIOR_TARGET, JADEITE_SLIP, JADEITE_STONE, JADEITE_CHARGE, JADEITE_PLATING, JADEITE_ARMOR, JADEITE_FIRE, FDS_QUANTUM, BOMB_DRIFT, ENGINE_GLOW
  }

  private static final Domain[] DOMAINS = Domain.values();
  private static volatile SimulationRandom current;
  private final Thread owner = Thread.currentThread();
  private static final String[] KINDS = {"", ".seed", ".shuffle"};
  private final SimulationRandomStream[] streams = new SimulationRandomStream[DOMAINS.length * KINDS.length];
  private final long seed;
  private int suspended;
  private boolean deployed;
  private int traceTick;
  private String intervalCaller;
  private IntervalUtil queueClock;
  private int surroundWarheads;
  private long surroundDigest;
  private long stingerDraws, stingerDigest;
  private SimulationRandomVisuals visuals;
  static final int TRACE_LIMIT = Integer.getInteger("traceRng", 0);
  static final int TRACE_TIMERS = Math.min(12, TRACE_LIMIT);
  static final boolean TRACE_STREAMS = Boolean.getBoolean("traceStreams");
  static final boolean ENCOUNTER = Boolean.getBoolean("encounter") && Boolean.getBoolean("worldStreams");
  private static int setupIndex;
  private SetupTrace setup;
  private final java.util.TreeMap<String, long[]> weaponCalls = TRACE_LIMIT > 0 ? new java.util.TreeMap<>() : null;
  private String previousWeapon;
  private long[] weaponCounter;

  private SimulationRandom(long seed) {
    this.seed = seed;
    if (TRACE_LIMIT > 0) setup = new SetupTrace(++setupIndex, seed);
    // The name is the persistent key. Ordinals are just offsets injected in this process.
    for (int i = 0; i < streams.length; i++) streams[i] = SimulationRandomStream.named(seed, name(i));
  }

  private static String name(int index) {
    return DOMAINS[index % DOMAINS.length].name() + KINDS[index / DOMAINS.length];
  }

  public static void register(Instrumentation inst) {
    // In encounter mode the order must be CampaignRandom, SimulationRandom, ArcGeometry.
    // All three belong to the same transformer group, after Prepatcher.
    inst.addTransformer(new SimulationRandomCalls(), ENCOUNTER);
  }

  /** Called once with the ordered ScriptStore JARs, before loading their classes. */
  public static void resources(List<String> jars) throws java.io.IOException {
    SimulationRandomCalls.resources(jars);
  }

  public static synchronized void start(long seed) {
    if (current != null) throw new IllegalStateException("A simulation is already active");
    SimulationRandomCalls.check();
    current = new SimulationRandom(seed);
  }

  private static SimulationRandom requireOwner() {
    var battle = current;
    if (battle == null || battle.owner != Thread.currentThread())
      throw new IllegalStateException("No simulation on this thread");
    return battle;
  }

  public static void pause() {
    requireOwner().suspended++;
  }
  public static void resume() {
    var battle = requireOwner();
    if (battle.suspended == 0) throw new IllegalStateException("Unbalanced simulation resume");
    battle.suspended--;
  }

  // Stinger owns separate per-mount generators. Keep their history here across CombatEffects.close(),
  // including the independent pre-tick fixtures and any accidental draw while other hooks are paused.
  static void stingerDraw(long mount, int kind, long bits) {
    var battle = requireOwner();
    long digest = SimulationRandomStream.mix(battle.stingerDigest + mount);
    digest = SimulationRandomStream.mix(digest + kind);
    battle.stingerDigest = SimulationRandomStream.mix(digest + bits);
    battle.stingerDraws++;
  }

  public static long fingerprint() {
    var battle = requireOwner();
    long result = SimulationRandomStream.mix(battle.seed);
    for (SimulationRandomStream s : battle.streams)
      if (s.calls() != 0) result ^= SimulationRandomStream.mix(s.digest() + s.calls());
    if (battle.surroundWarheads != 0)
      result ^= SimulationRandomStream.mix(battle.surroundDigest + battle.surroundWarheads);
    if (battle.stingerDraws != 0) result ^= SimulationRandomStream.mix(battle.stingerDigest + battle.stingerDraws);
    return result;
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
      if (stream.calls() != 0) line.append(' ').append(name(i)).append('=').append(stream.calls()).append('/')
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
    var battle = current;
    if (battle == null || battle.owner != Thread.currentThread() || battle.traceTick > TRACE_LIMIT
        || battle.suspended != 0)
      return;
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
    var battle = current;
    if (battle != null && battle.owner == Thread.currentThread() && battle.traceTimers())
      battle.intervalCaller = caller;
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
      if (battle.suspended != 0) throw new IllegalStateException("Simulation left paused");
      SimulationRandomCalls.check();
      var usage = new StringBuilder();
      for (int i = 0; i < battle.streams.length; i++) {
        SimulationRandomStream s = battle.streams[i];
        if (s.calls() != 0) usage.append(' ').append(name(i)).append('=').append(s.calls());
      }
      if (battle.stingerDraws != 0) usage.append(" STINGER=").append(battle.stingerDraws);
      System.out.printf("[Probe] RNG v16 seed=%d fingerprint=%016x classes=%d draws%s%n", battle.seed, fingerprint(),
          SimulationRandomCalls.classes.get(), usage);
    } finally {
      current = null;
    }
  }

  public static boolean active() {
    var battle = current;
    return battle != null && battle.owner == Thread.currentThread() && battle.suspended == 0;
  }

  public static Random stream(int slot) {
    return requireOwner().streams[slot];
  }

  // RC10 missiles have no ship id. Number only Farsight Proliferation AI creations.
  // The mod stores the key in missileId, including for all subsequent target changes.
  public static int surroundMissile(Object missile, ShipAPI source) {
    if (!active()) return missile.hashCode();
    var battle = requireOwner();
    var id = source == null ? null : source.getId();
    long owner = id == null || id.isEmpty() ? battle.seed : id.hashCode();
    int key = (int) SimulationRandomStream.mix(owner ^ ((long) ++battle.surroundWarheads << 32));
    battle.surroundDigest = Long.rotateLeft(battle.surroundDigest, 19) ^ Integer.toUnsignedLong(key);
    return key;
  }

  public static int surroundTarget(Object target) {
    if (active() && target instanceof ShipAPI ship) {
      var id = ship.getId();
      if (id != null && !id.isEmpty()) return id.hashCode();
    }
    return target.hashCode();
  }

  static SimulationRandomVisuals visuals() {
    var battle = requireOwner();
    if (battle.visuals == null) battle.visuals = new SimulationRandomVisuals(battle.seed);
    return battle.visuals;
  }

  /** ARC creates a static timer while the plug-in repository loads, before the battle has a seed.
   * Keep its range and cadence, but give this battle its own first and subsequent intervals. */
  public static IntervalUtil queueClock(IntervalUtil original) {
    if (!active()) return original;
    var battle = requireOwner();
    if (battle.queueClock == null) {
      if (TRACE_TIMERS > 0) intervalCaller("arc/plugin/RunnableQueuePlugin.advance@clock/<init>");
      battle.queueClock = new IntervalUtil(original.getMinInterval(), original.getMaxInterval());
      if (TRACE_TIMERS > 0) intervalCaller(null);
    }
    return battle.queueClock;
  }

  static void deployed() {
    requireOwner().deployed = true;
  }

  // RC10 initializes the missile engine glow on its first render or advance. Both paths
  // consume the same draw, but in different order relative to weapon timers.
  // A shared render stream also shifts the EMP decal timer. Keep this lazy
  // initialization separate after deployment and retain the original setup sequence.
  public static double engineGlowPhase() {
    if (!active()) return Math.random();
    return draw(requireOwner().deployed ? Domain.ENGINE_GLOW.ordinal() : Domain.ENGINE.ordinal());
  }

  public static double draw(int slot) {
    if (!active()) return Math.random();
    var battle = requireOwner();
    if (TRACE_LIMIT > 0 && battle.setup != null && (slot == Domain.TIMER.ordinal() || slot == Domain.ENGINE.ordinal()))
      battle.setup.record(name(slot), 2);
    return battle.streams[slot].nextDouble();
  }

  public static void shuffle(List<?> list, int slot) {
    if (!active()) {
      Collections.shuffle(list);
      return;
    }
    var battle = requireOwner();
    var source = battle.streams[2 * DOMAINS.length + slot];
    long start = source.calls();
    Collections.shuffle(list, source);
    if (TRACE_LIMIT > 0 && battle.setup != null && slot == Domain.MOD.ordinal())
      battle.setup.record("MOD.shuffle", source.calls() - start);
  }

  public static long nextSeed(int slot) {
    var battle = requireOwner();
    if (TRACE_LIMIT > 0 && battle.setup != null && slot == Domain.MOD.ordinal()) battle.setup.record("MOD.seed", 2);
    var source = battle.streams[DOMAINS.length + slot];
    if (TRACE_LIMIT > 0 && slot == Domain.RENDER.ordinal() && battle.traceTick <= TRACE_LIMIT) {
      var origin = StackWalker.getInstance().walk(s -> s.skip(1).limit(10)
          .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
      System.out.printf("[VisualSeed] tick=%d draw=%d caller=%s%n", battle.traceTick, source.calls() / 2 + 1, origin);
    }
    return source.nextLong();
  }

  // Hydrofoil initializes its static coordinate tables on first use. All ten have
  // distinct parameters. The load order and tick must not consume a gameplay seed.
  public static long hydrofoilCoords(int length, float minRadius, float minSize, float regionSize, float delayMult) {
    long key = SimulationRandomStream.mix(requireOwner().seed ^ 0x485944524f474658L); // HYDROGFX
    key = SimulationRandomStream.mix(key + length);
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(minRadius));
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(minSize));
    key = SimulationRandomStream.mix(key + Float.floatToRawIntBits(regionSize));
    return SimulationRandomStream.mix(key + Float.floatToRawIntBits(delayMult));
  }

  // Preserve Misc's seedUniquifier update. During battle the result depends only on this battle.
  public static long gameSeed(long original, int slot) {
    return active() ? nextSeed(slot) : original;
  }

  // Only Misc.genUID's combat fallback. No change to JDK methods or general UUID users.
  public static UUID gameId() {
    if (!active()) return UUID.randomUUID();
    var battle = requireOwner();
    if (TRACE_LIMIT > 0 && battle.setup != null) battle.setup.record("ID", 4);
    return battle.streams[Domain.ID.ordinal()].entityId();
  }

  public static Random lazy(Random original, int slot) {
    return active() && original != null ? stream(slot) : original;
  }

  public static int excelsiorTarget(Random original, int bound) {
    return lazy(original, Domain.EXCELSIOR_TARGET.ordinal()).nextInt(bound);
  }

  public static Random splitSource(Random original) {
    return active() ? stream(Domain.HULL_SPLIT.ordinal()) : original;
  }
}
