import java.lang.management.ManagementFactory;

/** Cumulative times at resource loading boundaries on the owner thread. */
record LoadTiming(long wall, long main, long process) {
  private static final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
  private static final java.lang.management.OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
  private static LoadTiming start;

  private static LoadTiming now() {
    long main = threads.isCurrentThreadCpuTimeSupported() && threads.isThreadCpuTimeEnabled()
        ? threads.getCurrentThreadCpuTime() : -1;
    long process = os instanceof com.sun.management.OperatingSystemMXBean cpu ? cpu.getProcessCpuTime() : -1;
    return new LoadTiming(System.nanoTime(), main, process);
  }

  static long begin() {
    start = now();
    return start.wall;
  }

  private static long delta(long a, long b) {
    return a >= 0 && b >= a ? b - a : -1;
  }

  static long mark(String phase) {
    if (start == null) return -1;
    var end = now();
    long elapsed = end.wall - start.wall;
    System.out.printf(java.util.Locale.ROOT, "[Timing] %s wallNs=%d mainCpuNs=%d processCpuNs=%d%n", phase, elapsed,
        delta(start.main, end.main), delta(start.process, end.process));
    return elapsed;
  }
}
