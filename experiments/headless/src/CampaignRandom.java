import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Owner-thread randomness for implicit campaign choices. Each consumer method gets independent
 * streams for direct draws, construction seeds and shuffles. Explicit Random arguments and the
 * seeded StarSystemGenerator stream stay in the game. One campaign per disposable process.
 */
public final class CampaignRandom {
  private static volatile CampaignRandom current;
  private final Thread owner = Thread.currentThread();
  private final long seed;
  private final Map<String, SimulationRandomStream> generation = new TreeMap<>();
  private Map<String, SimulationRandomStream> reload;
  private final Map<String, SimulationRandomStream> simulation = new TreeMap<>();
  private Map<String, SimulationRandomStream> active = generation;
  private boolean inEncounter;
  private String contact;
  private Random tradePicker;
  private long phaseSeed;
  private int uidCallback, uidCount;
  private final Map<String, Integer> uidSites = new java.util.LinkedHashMap<>();
  private long uidGapStart = -1;
  private Map<String, Integer> uidGapSites;

  static void register(Instrumentation instrumentation) {
    // The JVM orders transformer groups across agents, not by the time of this call. Let
    // Prepatcher replace the existing seeded terrain sites before we route implicit seeds.
    if (Boolean.getBoolean("worldStreams")) instrumentation.addTransformer(new CampaignRandomCalls(), true);
  }

  private CampaignRandom(long seed) {
    this.seed = seed;
    phaseSeed = SimulationRandomStream.mix(seed);
  }

  static synchronized void start(long seed) {
    if (current != null || seed <= 0) throw new IllegalStateException("Expected a fresh sector with positive seed");
    CampaignRandomCalls.check();
    current = new CampaignRandom(seed);
  }

  static void enterReload() {
    var scope = owner();
    if (scope.active != scope.generation) throw new IllegalStateException("Reload requires generation");
    enterReload(scope);
  }

  static void enterCheckpointReload() {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter || scope.reload != null)
      throw new IllegalStateException("Expected a single load between campaign ticks");
    enterReload(scope);
  }

  private static void enterReload(CampaignRandom scope) {
    scope.phaseSeed = SimulationRandomStream.mix(scope.seed ^ 0x72656c6f6164L);
    scope.active = scope.reload = new TreeMap<>();
  }

  static void enterSimulation() {
    var scope = owner();
    if (scope.active == scope.simulation) throw new IllegalStateException("Already simulating");
    scope.phaseSeed = SimulationRandomStream.mix(~scope.seed);
    scope.active = scope.simulation;
  }

  // Only for the fleet injected by --encounter. Its commander and loadout must not depend
  // on the number of unrelated officers generated in this sector before the test.
  static <T> T contact(long seed, java.util.function.Supplier<T> factory) {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter || scope.contact != null)
      throw new IllegalStateException("Expected a campaign tick before battle");
    scope.contact = "contact/" + seed + "/";
    try {
      return factory.get();
    } finally {
      scope.contact = null;
    }
  }

  // Keep the campaign suspended for the entire encounter, even during observer callbacks
  // that pause the battle's own streams. The same simulation streams resume on return.
  static void enterEncounter() {
    var scope = owner();
    if (scope.active != scope.simulation || scope.inEncounter)
      throw new IllegalStateException("Expected a running campaign");
    scope.inEncounter = true;
  }

  static void leaveEncounter() {
    var scope = owner();
    if (!scope.inEncounter) throw new IllegalStateException("No encounter");
    scope.inEncounter = false;
  }

  static synchronized void finish(Path table) {
    var scope = owner();
    if (scope.inEncounter) throw new IllegalStateException("Encounter still active");
    current = null;
    CampaignRandomCalls.check();
    if (table == null) return;
    try (var writer = Files.newBufferedWriter(table)) {
      writer.write("phase\tmethod\tcalls\tdigest\n");
      var phases = scope.reload == null ? List.of(scope.generation, scope.simulation)
          : List.of(scope.generation, scope.reload, scope.simulation);
      for (var phase : phases) {
        String name = phase == scope.generation ? "generation" : phase == scope.reload ? "reload" : "simulation";
        // Empty or singleton shuffles ask for a generator but draw no bits. Only
        // streams actually consumed belong in the table and in its row counts.
        phase.values().removeIf(s -> s.calls() == 0);
        for (var pair : phase.entrySet()) {
          SimulationRandomStream s = pair.getValue();
          writer.write(name + "\t" + pair.getKey() + "\t" + s.calls() + "\t" + Long.toHexString(s.digest()) + "\n");
        }
      }
    } catch (IOException error) {
      throw new UncheckedIOException(error);
    }
    System.out.printf("[Campaign] independent random streams generation=%d simulation=%d%n", scope.generation.size(),
        scope.simulation.size());
    if (scope.reload != null) System.out.printf("[Campaign] reload random streams=%d%n", scope.reload.size());
  }

  private static CampaignRandom owner() {
    var scope = current;
    if (scope == null || scope.owner != Thread.currentThread()) throw new IllegalStateException("No campaign owner");
    return scope;
  }

  private static SimulationRandomStream stream(String name) {
    var scope = owner();
    if (scope.inEncounter) throw new IllegalStateException("Campaign stream during encounter");
    if (scope.contact != null) name = scope.contact + name;
    var result = scope.active.get(name);
    if (result != null) return result;
    var created = SimulationRandomStream.named(scope.phaseSeed, name);
    scope.active.put(name, created);
    return created;
  }

  public static boolean active() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter;
  }

  public static boolean simulating() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter
        && scope.active == scope.simulation;
  }

  public static boolean generating() {
    var scope = current;
    return scope != null && scope.owner == Thread.currentThread() && !scope.inEncounter
        && scope.active == scope.generation;
  }

  static long lazyDraws(String desc) {
    if (!active()) return 0;
    String prefix = "org/lazywizard/lazylib/MathUtils.getRandomNumberInRange" + desc + "/direct@";
    long total = 0;
    for (var entry : owner().generation.entrySet())
      if (entry.getKey().startsWith(prefix)) total += entry.getValue().calls();
    return total;
  }

  static long generatedIds() {
    if (!active()) return 0;
    var ids = owner().active.get("Misc.genUID");
    // entityId draws two longs, each consuming two next(32) calls.
    return ids == null ? 0 : ids.calls() / 4;
  }

  static long draws(String site) {
    if (!active()) return 0;
    var source = owner().active.get(site);
    return source == null ? 0 : source.calls();
  }

  static long draws() {
    if (!active()) return 0;
    long total = 0;
    for (SimulationRandomStream stream : owner().active.values()) total += stream.calls();
    return total;
  }

  static String phase() {
    var scope = owner();
    return scope.active == scope.generation ? "generation" : scope.active == scope.reload ? "reload" : "simulation";
  }

  static void checkpoint(long tick) {
    if (!TRACE_CALLERS || tick > 3 && tick != 60 && tick != 120) return;
    var trace = new StringBuilder();
    owner().simulation.forEach((key, stream) -> {
      if (stream.calls() != 0) trace.append("[WorldRoll] tick=").append(tick).append(" calls=").append(stream.calls())
          .append(" digest=").append(Long.toHexString(stream.digest())).append(" site=").append(key).append('\n');
    });
    System.out.print(trace);
  }

  // One shared library call can serve hundreds of unrelated scripts. Locate its
  // external consumer without rewriting every caller or resolving descriptor types.
  private static final StackWalker CALLERS = StackWalker.getInstance();
  private static final boolean TRACE_CALLERS = Boolean.getBoolean("traceCallers");

  private static boolean wrapper(String type) {
    // The JVM normally hides lambda adapters. Never put a hidden class address
    // or a generated forwarding class in a persistent stream key.
    if (type.indexOf('/') >= 0 || type.contains("$$Lambda$")) return true;
    return switch (type) {
      case "CampaignRandom", "com.fs.starfarer.api.util.IntervalUtil", "com.fs.starfarer.api.util.WeightedRandomPicker",
          "com.fs.starfarer.api.util.Misc", "org.lazywizard.lazylib.MathUtils" ->
        true;
      default -> type.startsWith("com.fs.starfarer.api.util.WeightedRandomPicker$");
    };
  }

  private static String consumer(String site) {
    return CALLERS.walk(frames -> frames.dropWhile(frame -> wrapper(frame.getClassName())).findFirst()
        .map(frame -> site + "@" + frame.getClassName() + "." + frame.getMethodName()).orElse(site));
  }

  public static Random lazy(Random source, String site) {
    if (source == null || !active()) return source;
    String key = consumer(site);
    var result = stream(key);
    if (TRACE_CALLERS && result.calls() < 4 && key.contains("(II)I/direct@data.hullmods.")) {
      var stack = CALLERS.walk(frames -> frames.filter(f -> !wrapper(f.getClassName())).limit(15)
          .map(f -> f.getClassName() + "." + f.getMethodName()).toList());
      System.out.printf("[LazyCall] site=%s bitsCalls=%d stack=%s%n", key, result.calls(), stack);
    }
    return result;
  }

  public static double libraryDraw(String site) {
    if (!active()) return Math.random();
    Random special = current.tradePicker;
    if (special != null && site.equals("com/fs/starfarer/api/util/WeightedRandomPicker.pick()Ljava/lang/Object;/draw"))
      return special.nextDouble();
    return stream(consumer(site)).nextDouble();
  }

  // Stock picker.pick() multiplies a double by the float total before casting. Calling
  // picker.pick(Random) instead would change that calculation to Random.nextFloat().
  public static Object trade(com.fs.starfarer.api.util.WeightedRandomPicker<?> picker, Random source) {
    if (source == null || !active() || picker.getClass() != com.fs.starfarer.api.util.WeightedRandomPicker.class
        || picker.getRandom() != null)
      return picker.pick();
    var scope = owner();
    Random previous = scope.tradePicker;
    try {
      scope.tradePicker = source;
      return picker.pick();
    } finally {
      scope.tradePicker = previous;
    }
  }

  // Invoked only inside the active branch of the scoped Kotlin collection adapters.
  public static Random collectionSource(String site) {
    return stream(site);
  }

  public static double draw(String site) {
    return active() ? stream(site).nextDouble() : Math.random();
  }

  public static long nextSeed(String site) {
    return stream(site).nextLong();
  }

  // Misc still advances seedUniquifier before the call, including on the owner thread.
  public static long gameSeed(long original) {
    return active() ? nextSeed(consumer("Misc.genRandomSeed")) : original;
  }

  public static void shuffle(List<?> list, String site) {
    if (active()) Collections.shuffle(list, stream(site));
    else Collections.shuffle(list);
  }

  public static Random direct(Random source, String site) {
    return source != null && active() ? stream(site) : source;
  }

  // NAGen.random is public. Remember the mod's own constructor result, so replacing
  // the field with an explicit generator also replaces the source on the owner thread.
  private static volatile Random originalNebula;

  public static void nebulaDefault(Random source) {
    originalNebula = source;
  }

  public static Random nebula(Random source, String site) {
    return source == originalNebula ? direct(source, site) : source;
  }

  // Work done by the engine between two plugins can account for thousands of
  // allocations. Keep those IDs separate, even when neither callback is traced.
  static void beginUidGap() {
    if (!active()) return;
    var scope = owner();
    if (scope.active != scope.generation) return;
    if (scope.uidCallback != 0 && scope.uidCount > 128) {
      long sampled = scope.uidSites.values().stream().mapToLong(Integer::longValue).sum();
      System.out.printf("[UIDSites] n=%d ids=%d sampled=%d%n", scope.uidCallback, scope.uidCount, sampled);
      scope.uidSites.forEach(
          (site, count) -> System.out.printf("[UIDSite] n=%d count=%d stack=%s%n", scope.uidCallback, count, site));
    }
    scope.uidSites.clear();
    scope.uidCallback = 0;
    scope.uidGapStart = generatedIds();
  }

  static void beginUidCallback(int callback, boolean selected) {
    if (!active()) return;
    var scope = owner();
    if (scope.active != scope.generation) return;
    long total = generatedIds();
    long start = scope.uidGapStart;
    scope.uidGapStart = -1;
    if (start >= 0 && total > start) {
      long sampled = scope.uidGapSites.values().stream().mapToLong(Integer::longValue).sum();
      System.out.printf("[UIDGap] n=%d start=%d total=%d ids=%d sampled=%d%n", callback, start, total, total - start,
          sampled);
      scope.uidGapSites
          .forEach((site, count) -> System.out.printf("[UIDGapSite] n=%d count=%d stack=%s%n", callback, count, site));
      scope.uidGapSites.clear();
    }
    scope.uidCallback = selected ? callback : 0;
    scope.uidCount = 0;
    if (selected) System.out.printf("[UIDStart] n=%d total=%d%n", callback, total);
  }

  private void traceGapId() {
    if (uidGapSites == null) uidGapSites = new java.util.LinkedHashMap<>();
    var site = CALLERS.walk(frames -> frames.skip(2).limit(10)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList().toString());
    if (uidGapSites.size() < 32 || uidGapSites.containsKey(site)) uidGapSites.merge(site, 1, Integer::sum);
  }

  private void traceId(long total, UUID id) {
    String stack = null;
    if (uidCount < 8192) {
      stack = CALLERS.walk(frames -> frames.skip(2).limit(12)
          .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList().toString());
      if (uidSites.size() < 128 || uidSites.containsKey(stack)) uidSites.merge(stack, 1, Integer::sum);
    }
    if (uidCount == 128) {
      System.out.printf("[UIDCall] n=%d truncated=true%n", uidCallback);
    } else if (uidCount < 128) {
      System.out.printf("[UIDCall] n=%d index=%d total=%d id=%s stack=%s%n", uidCallback, uidCount + 1, total, id,
          stack);
    }
    uidCount++;
  }

  // The fallback in Misc.genUID only generates identifiers for in-game entities.
  public static UUID gameId() {
    if (!active()) return UUID.randomUUID();
    var scope = owner();
    var source = stream("Misc.genUID");
    var id = source.entityId();
    if (scope.active == scope.generation) {
      if (scope.uidCallback != 0) scope.traceId(source.calls() / 4, id);
      else if (scope.uidGapStart >= 0 && source.calls() / 4 - scope.uidGapStart <= 4096) scope.traceGapId();
    }
    return id;
  }
}
