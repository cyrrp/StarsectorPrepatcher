import java.util.HashMap;
import java.util.List;

/** Group consecutive sector counter reads from the same 12-frame caller path.
 * Each phase/tick owns its site numbers. Keep no sector or stack frame references. */
final class CampaignWorldIds {
  private static final boolean ENABLED = Boolean.getBoolean("traceCallers") && Boolean.getBoolean("worldStreams");
  private static CampaignWorldIds current;
  private static int steps;
  private final StackWalker walker = StackWalker.getInstance();
  private final HashMap<List<String>, Integer> sites = new HashMap<>();
  private final String label;
  private final StringBuilder rows = new StringBuilder();
  private long first, total;
  private int count, site;

  private CampaignWorldIds(String phase, int tick) {
    label = " phase=" + phase + " tick=" + tick;
  }

  static void setup(String phase) {
    if (!ENABLED || !CampaignRandom.active()) return;
    stop();
    current = new CampaignWorldIds(phase, 0);
    steps = 0;
  }

  static void step(int next) {
    if (!ENABLED || steps >= 3 || !CampaignRandom.active()) return;
    stop();
    current = new CampaignWorldIds("step", next);
    steps++;
  }

  static void stop() {
    if (current == null) return;
    var ids = current;
    current = null;
    ids.flush();
    System.out.println(ids.rows.append("[IdTotal]").append(ids.label).append(" n=").append(ids.total));
  }

  static void observe(long id) {
    var ids = current;
    if (ids == null || !CampaignRandom.active()) return;
    // Skip this observer, traceEngineId and RC10 genUID. Include the immediate consumer.
    var stack = ids.walker.walk(s -> s.skip(3).limit(12)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
    ids.total++;
    var known = ids.sites.get(stack);
    if (known != null && known == ids.site && id == ids.first + ids.count) {
      ids.count++;
      return;
    }
    ids.flush();
    if (known == null) {
      known = ids.sites.size() + 1;
      ids.sites.put(stack, known);
      ids.rows.append("[IdSite]").append(ids.label).append(" site=").append(known).append(" stack=").append(stack)
          .append('\n');
    }
    ids.site = known;
    ids.first = id;
    ids.count = 1;
  }

  private void flush() {
    if (count == 0) return;
    rows.append("[IdSeries]").append(label).append(" first=").append(Long.toHexString(first)).append(" n=")
        .append(count).append(" site=").append(site).append('\n');
    if (rows.length() >= 32768) {
      System.out.print(rows);
      rows.setLength(0);
    }
  }
}
