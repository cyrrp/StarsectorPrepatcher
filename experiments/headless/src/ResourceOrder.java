import com.starsector.prepatcher.headless.core.PluginOrder;
import java.util.*;
import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.classfile.instruction.*;

/**
 * RC10 ResourceLoaderState.init. The priority queue's chosen list
 * is a subsequence of 'all' built by a pure predicate on each queue entry's enum.
 * Entries use Object.equals; if a reference repeats it is selected every time
 * or never. The original addAll(0, chosen) is left intact. No reordering, extra
 * identity hashes, copying of entries, or changes to the chosen list. Plugin
 * registration after the script loader joins has a separate, optional order.
 */
public final class ResourceOrder {
  static boolean invoked;
  static byte[] install(ClassModel m) {
    var cf = ClassFile.of();
    int[] sites = {0};
    byte[] bytes = cf.transformClass(m, ClassTransform.transformingMethodBodies(
        method -> method.methodName().equalsString("init") && method.methodType().equalsString("(Ljava/util/Map;)V"),
        (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
              && i.owner().asInternalName().equals("java/util/List") && i.name().equalsString("removeAll")
              && i.type().equalsString("(Ljava/util/Collection;)Z")) {
            sites[0]++;
            b.invokestatic(ClassDesc.of("ResourceOrder"), "partition",
                MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/util/Collection;)Z"));
          } else b.with(e);
        }));
    if (sites[0] != 1) throw new IllegalStateException("Unrecognised resource selection");
    return Boolean.getBoolean("frPluginOrder") ? PluginOrder.apply(bytes) : bytes;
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
    boolean changed = linear ? removeSubsequence(all, list) : all.removeAll(list);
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
  static boolean removeSubsequence(List<Object> all, List<?> list) {
    if (list.isEmpty()) return false;
    int n = all.size(), k = list.size(), keep = 0, skip = 0;
    for (int i = 0; i < n; i++) {
      var obj = all.get(i);
      if (skip < k && obj == list.get(skip)) {
        skip++;
        continue;
      }
      if (i != keep) all.set(keep, obj);
      keep++;
    }
    if (skip != k) throw new AssertionError("Selection is not a subsequence");
    all.subList(keep, n).clear();
    return true;
  }
}
