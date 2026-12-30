import com.starsector.prepatcher.headless.core.HostilitySums;

/** CLI accounting and differential verification of RC10 hostility sums. */
final class HostilityProbe implements HostilitySums.Probe {
  private static final boolean VERIFY = "verify".equals(System.getProperty("hostility"));
  private static long visits, hits, pairs, checked, eligible, comparisons;

  static void start() {
    visits = hits = pairs = checked = eligible = comparisons = 0;
    HostilitySums.start(new HostilityProbe());
  }

  @Override
  public void visit() {
    visits++;
  }

  @Override
  public boolean verify(int factions, boolean hit) {
    eligible++;
    long work = (long) factions * (factions - 1);
    comparisons += work;
    if (hit) {
      hits++;
      pairs += work;
    }
    return VERIFY;
  }

  @Override
  public void checked() {
    checked++;
  }

  static void finish() {
    HostilitySums.finish();
    if (VERIFY && hits != checked) throw new IllegalStateException("Incomplete hostility-sum experiment");
    System.out.printf(
        "[Hostility] verification=%s visits=%d matches=%d checked=%d pairs=%d eligible=%d comparisons=%d%n", VERIFY,
        visits, hits, checked, pairs, eligible, comparisons);
  }
}
