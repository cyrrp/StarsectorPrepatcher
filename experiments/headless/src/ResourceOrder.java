import com.starsector.prepatcher.headless.core.PluginOrder;
import java.lang.classfile.ClassModel;
import java.util.*;

/** CLI measurements around the shared RC10 selection. */
public final class ResourceOrder {
  static boolean invoked;

  static byte[] install(ClassModel model) {
    return PluginOrder.apply(model, ResourceOrder.class.describeConstable().orElseThrow(),
        Boolean.getBoolean("frPluginOrder"));
  }

  public static boolean partition(List<Object> all, Collection<?> chosen) {
    if (invoked) throw new AssertionError("Unexpected second queue");
    invoked = true;
    boolean linear = Boolean.getBoolean("resourceOrder");
    if (!(all instanceof ArrayList && chosen instanceof ArrayList<?> list))
      throw new IllegalStateException("Unexpected RC10 lists");
    int n = all.size();
    var original = all.toArray();
    long t = System.nanoTime();
    boolean changed = linear ? PluginOrder.partition(all, list) : all.removeAll(list);
    long dt = System.nanoTime() - t;
    // Outside the timed area. Validate survivors by identity, independent of list.equals.
    int survivor = 0, selected = 0;
    for (var e : original) {
      if (selected < list.size() && e == list.get(selected)) selected++;
      else if (all.get(survivor++) != e) throw new AssertionError("Reordered resource");
    }
    if (survivor != all.size() || selected != list.size() || changed != !list.isEmpty())
      throw new AssertionError("Changed cardinality");
    System.out.printf(Locale.ROOT, "[Probe] priority linear=%s queue=%d chosen=%d survivors=%d ms=%.3f verified%n",
        linear, n, list.size(), all.size(), dt / 1e6);
    return changed;
  }
}
