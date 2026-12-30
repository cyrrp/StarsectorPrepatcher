import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordingFile;

/**
 * Read --sample output offline. Count main-thread JFR samples, not method calls or elapsed time.
 * An inclusive sample counts once for each name in the stack. Recursive calls do not double count.
 */
public final class Hotspots {
  private static final class Scope {
    long samples;
    final Map<String, Long> self = new HashMap<>();
    final Map<String, Long> inclusive = new HashMap<>();

    void add(ArrayList<String> stack, long weight) {
      samples += weight;
      self.merge(stack.getFirst(), weight, Long::sum);
      for (String id : new HashSet<>(stack)) inclusive.merge(id, weight, Long::sum);
    }

    void print(String key, String kind, Map<String, Long> values, int n) {
      values.entrySet().stream()
          .sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
          .limit(n).forEach(entry -> System.out.printf(Locale.ROOT, "%s\t%s\t%d\t%d\t%.2f\t%s%n", key, kind,
              entry.getValue(), samples, 100.0 * entry.getValue() / samples, entry.getKey()));
    }
  }

  private static String qualifier(String name) {
    return switch (name) {
      case "com.fs.starfarer.combat.CombatEngine.advance" -> "combat";
      case "com.fs.starfarer.campaign.CampaignEngine.advance" -> "campaign";
      case "CampaignSetup.generate" -> "generate";
      case "Boot.boot" -> "boot";
      case "SceneWriter.commit", "com.starsector.prepatcher.headless.client.SceneWriter.commit" -> "scene";
      case "StateTrace.commit" -> "state";
      case "CombatSetup.prepare" -> "deploy";
      default -> null;
    };
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 1 || args.length > 3)
      throw new IllegalArgumentException("Expected recording [rows [method substring]]");
    var groups = new java.util.TreeMap<String, Scope>();
    var stack = new ArrayList<String>();
    double gc = 0;
    try (var recording = new RecordingFile(Path.of(args[0]))) {
      while (recording.hasMoreEvents()) {
        RecordedEvent event = recording.readEvent();
        String key = event.getEventType().getName();
        if (key.equals("jdk.GarbageCollection")) {
          gc += event.getDuration("sumOfPauses").toNanos() / 1e6;
          continue;
        }
        boolean alloc = key.equals("jdk.ObjectAllocationSample");
        if (!(alloc || key.equals("jdk.ExecutionSample") || key.equals("jdk.NativeMethodSample"))) continue;
        var thread = alloc ? event.getThread() : event.getThread("sampledThread");
        var trace = event.getStackTrace();
        if (thread == null || !"main".equals(thread.getJavaName()) || trace == null) continue;
        stack.clear();
        String scope = null;
        boolean match = args.length < 3;
        for (RecordedFrame frame : trace.getFrames()) {
          if (!frame.isJavaFrame()) continue;
          var m = frame.getMethod();
          String id = m.getType().getName() + "." + m.getName();
          if (scope == null) scope = qualifier(id);
          if (!match && id.contains(args[2])) match = true;
          stack.add(id);
        }
        if (!match || stack.isEmpty()) continue;
        if (scope == null) scope = trace.isTruncated() ? "truncated" : "other";
        String kind = alloc ? "allocBytes" : key.equals("jdk.ExecutionSample") ? "java" : "native";
        groups.computeIfAbsent(scope + "\t" + kind, ignored -> new Scope()).add(stack,
            alloc ? event.getLong("weight") : 1L);
      }
    }
    int limit = args.length > 1 ? Integer.parseInt(args[1]) : 12;
    System.out.println("scope\tmeasure\tregion\tweight\ttotal\tpercent\tmethod");
    groups.forEach((key, scope) -> {
      scope.print(key, "self", scope.self, limit);
      scope.print(key, "inclusive", scope.inclusive, limit);
    });
    System.err.printf(Locale.ROOT, "Total recorded GC pauses %.3f ms%n", gc);
  }
}
