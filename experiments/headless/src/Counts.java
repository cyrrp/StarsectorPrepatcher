package probe;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** Compatibility diagnostics. Count actual calls even if a mod catches an exception. */
public final class Counts {
  private static final ConcurrentHashMap<String, LongAdder> calls = new ConcurrentHashMap<>();
  private static final Set<String> seen = ConcurrentHashMap.newKeySet();
  private static final boolean trace = Boolean.getBoolean("traceCallers");
  public static volatile String phase = "boot";

  private static int category(String method) {
    if (method.startsWith("GL")) return 0;
    if (method.startsWith("Display.") || method.startsWith("SharedDrawable.")) return 1;
    if (method.startsWith("Sys.")) return 2;
    return 3;
  }

  public static void hit(String method) {
    String at = phase;
    String key = at + " " + method;
    calls.computeIfAbsent(key, k -> new LongAdder()).increment();
    if (at.equals("boot") && (!trace || category(method) > 1)) return;
    if (!trace && !seen.add(key)) return;
    var stack = StackWalker.getInstance().walk(s -> s.skip(2).limit(10)
        .map(f -> f.getClassName() + "." + f.getMethodName() + "@" + f.getByteCodeIndex()).toList());
    if (!trace || seen.add(key + " " + stack.subList(0, Math.min(4, stack.size()))))
      System.err.println("[Origin] " + key + " " + stack);
  }

  public static void verify(boolean strictTick, boolean cpuTextures) {
    for (String key : calls.keySet()) {
      int split = key.indexOf(' ');
      String at = key.substring(0, split);
      String method = key.substring(split + 1);
      if (strictTick && at.equals("advance")) throw new AssertionError("Unexpected device call " + key);
      if (category(method) < 2 && (cpuTextures || at.equals("advance") || at.equals("damage")))
        throw new AssertionError("Unexpected graphics call " + key);
    }
  }

  public static void report() {
    for (String at : new String[]{"boot", "setup", "damage", "advance", "after"}) {
      long[] total = new long[4];
      calls.keySet().stream().filter(k -> k.startsWith(at + " ")).sorted().forEach(k -> {
        String method = k.substring(at.length() + 1);
        long count = calls.get(k).sum();
        total[category(method)] += count;
        System.out.println("[Call] " + k + " " + count);
      });
      System.out.printf("[Probe] %s GL=%d Display=%d Sys=%d input=%d%n", at, total[0], total[1], total[2], total[3]);
    }
  }
}
