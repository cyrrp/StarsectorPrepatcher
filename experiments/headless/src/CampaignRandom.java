import com.starsector.prepatcher.headless.SimulationRandomStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Command-line observation and compatibility bindings for the shared campaign streams. */
public final class CampaignRandom extends com.starsector.prepatcher.headless.core.CampaignRandom {
  private static final boolean TRACE_CALLERS = Boolean.getBoolean("traceCallers");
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
    super(seed);
  }

  private static CampaignRandom local() {
    return (CampaignRandom) owner();
  }

  public static void start(long seed) {
    CampaignRandomCalls.check();
    activate(new CampaignRandom(seed));
  }

  static void finish(Path table) {
    var scope = local();
    finish();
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

  static long lazyDraws(String desc) {
    if (!active()) return 0;
    String prefix = "org/lazywizard/lazylib/MathUtils.getRandomNumberInRange" + desc + "/direct@";
    long total = 0;
    for (var entry : local().generation.entrySet())
      if (entry.getKey().startsWith(prefix)) total += entry.getValue().calls();
    return total;
  }

  static void checkpoint(long tick) {
    if (!TRACE_CALLERS || tick > 3 && tick != 60 && tick != 120) return;
    var trace = new StringBuilder();
    local().simulation.forEach((key, stream) -> {
      if (stream.calls() != 0) trace.append("[WorldRoll] tick=").append(tick).append(" calls=").append(stream.calls())
          .append(" digest=").append(Long.toHexString(stream.digest())).append(" site=").append(key).append('\n');
    });
    System.out.print(trace);
  }

  @Override
  protected boolean wrapper(String type) {
    return type.equals("org.lazywizard.lazylib.MathUtils") || super.wrapper(type);
  }

  public static Random lazy(Random source, String site) {
    if (source == null || !active()) return source;
    String key = consumer(site);
    var result = stream(key);
    if (TRACE_CALLERS && result.calls() < 4 && key.contains("(II)I/direct@data.hullmods.")) {
      var stack = CALLERS.walk(frames -> frames.filter(f -> !local().wrapper(f.getClassName())).limit(15)
          .map(f -> f.getClassName() + "." + f.getMethodName()).toList());
      System.out.printf("[LazyCall] site=%s bitsCalls=%d stack=%s%n", key, result.calls(), stack);
    }
    return result;
  }

  // Stock picker.pick() multiplies a double by the float total before casting. Calling
  // picker.pick(Random) instead would change that calculation to Random.nextFloat().
  public static Object trade(com.fs.starfarer.api.util.WeightedRandomPicker<?> picker, Random source) {
    if (source == null || !active() || picker.getClass() != com.fs.starfarer.api.util.WeightedRandomPicker.class
        || picker.getRandom() != null)
      return picker.pick();
    var scope = local();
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
    var scope = local();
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
    var scope = local();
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

  public static UUID gameId() {
    var id = com.starsector.prepatcher.headless.core.CampaignRandom.gameId();
    if (generating()) {
      var scope = local();
      if (scope.uidCallback != 0) scope.traceId(generatedIds(), id);
      else if (scope.uidGapStart >= 0 && generatedIds() - scope.uidGapStart <= 4096) scope.traceGapId();
    }
    return id;
  }
}
