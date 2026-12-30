import com.fs.starfarer.api.campaign.impl.items.CodexBlueprints;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.List;
import java.util.Locale;

/** Time both the untouched engine lookups and the indexed lookups in the same RC10 loop. */
public final class CodexProbe extends CodexBlueprints {
  private static final ThreadMXBean CPU = ManagementFactory.getThreadMXBean();
  private static final boolean INDEX = "index".equals(System.getProperty("codexLinks"));
  private final long start = CPU.getCurrentThreadCpuTime();

  public void finish() {
    long end = CPU.getCurrentThreadCpuTime();
    if (start < 0 || end < start) throw new IllegalStateException("Missing Codex owner CPU clock");
    System.out.printf(Locale.ROOT,
        "[Codex] mode=%s cpuMs=%.3f packages=%d queries=%d indexed=%d catalogs=%d resets=%d fallback=%s%n",
        INDEX ? "index" : "engine", (end - start) / 1e6, packages, queries, indexed, catalogs, resets, fallback);
  }

  @Override
  public void children(List<?> list) {
    if (INDEX) super.children(list);
  }

  @Override
  protected boolean reject(String kind, Object key, Object value) {
    if (Boolean.getBoolean("traceCallers")) {
      String id = key instanceof String s ? s : key == null ? "null" : key.getClass().getName();
      System.out.printf("[CodexReject] kind=%s id=%s type=%s%n", kind, id,
          value == null ? "null" : value.getClass().getName());
    }
    return false;
  }
}
