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
  static boolean invoked, pluginsOrdered;
  static byte[] install(ClassModel m) {
    var cf = ClassFile.of();
    int[] sites = {0, 0};
    boolean fr = Boolean.getBoolean("frPluginOrder");
    Instruction[] previous = new Instruction[2];
    byte[] bytes = cf.transformClass(m, ClassTransform.transformingMethodBodies(
        method -> method.methodName().equalsString("init") && method.methodType().equalsString("(Ljava/util/Map;)V"),
        (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
              && i.owner().asInternalName().equals("java/util/List") && i.name().equalsString("removeAll")
              && i.type().equalsString("(Ljava/util/Collection;)Z")) {
            sites[0]++;
            b.invokestatic(ClassDesc.of("ResourceOrder"), "partition",
                MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/util/Collection;)Z"));
          } else if (fr && scriptCall(previous[0], "Õ00000", "()V")
              && scriptCall(previous[1], "Ó00000", "()Ljava/util/Set;") && e instanceof InvokeInstruction i
              && i.opcode() == Opcode.INVOKEINTERFACE && i.owner().asInternalName().equals("java/util/Set")
              && i.name().equalsString("iterator") && i.type().equalsString("()Ljava/util/Iterator;")) {
                sites[1]++;
                b.invokestatic(ClassDesc.of("ResourceOrder"), "plugins",
                    MethodTypeDesc.ofDescriptor("(Ljava/util/Set;)Ljava/util/Iterator;"));
              } else
            b.with(e);
          if (e instanceof Instruction i) {
            previous[0] = previous[1];
            previous[1] = i;
          }
        }));
    if (sites[0] != 1 || sites[1] != (fr ? 1 : 0)) throw new IllegalStateException("Unrecognised resource selection");
    return bytes;
  }

  private static boolean scriptCall(Instruction instruction, String name, String descriptor) {
    return instruction instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals("com/fs/starfarer/loading/scripts/ScriptStore")
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  public static Iterator<String> plugins(Set<String> plugins) throws ReflectiveOperationException {
    if (pluginsOrdered) throw new IllegalStateException("Repeated plugin registration");
    // RC10 retains a copy of every queued name for script reloads. The worker consumes
    // a different list. Leave both intact, including the order of plain script loading.
    var history = Class.forName("com.fs.starfarer.loading.scripts.ScriptStore").getDeclaredField("õ00000");
    history.setAccessible(true);
    var names = (List<?>) history.get(null);
    var result = frOrder(names, plugins);
    System.out.printf("[Probe] FR plugin order queued=%d plugins=%d%n", names.size(), result.size());
    pluginsOrdered = true;
    return result.iterator();
  }

  static List<String> frOrder(List<?> names, Set<String> plugins) {
    // Match FR's incremental insertion. Pre-sizing by a queue with duplicate names
    // changes HashSet iteration order and therefore which plugin receives which draw.
    var scripts = new HashSet<String>();
    for (var name : names) scripts.add((String) Objects.requireNonNull(name));
    scripts.addAll(plugins);
    var result = new ArrayList<String>(plugins.size());
    for (var name : scripts) if (plugins.contains(name)) result.add(name);
    if (result.size() != plugins.size()) throw new IllegalStateException("Incomplete plugin registration");
    return result;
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
