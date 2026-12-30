package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.*;

/** RC10 resource priority selection and optional Fast Rendering plugin registration order. */
public final class PluginOrder {
  private static final ClassDesc HERE = PluginOrder.class.describeConstable().orElseThrow();
  private static final String TYPE = "(Ljava/util/Set;)Ljava/util/Iterator;";
  private static final String PARTITION = "(Ljava/util/List;Ljava/util/Collection;)Z";
  private static boolean partitioned;
  private static int queued = -1, registered;

  private PluginOrder() {}

  public static int queued() {
    return queued;
  }

  public static int registered() {
    return registered;
  }

  public static void check(boolean enabled) {
    if (enabled != (queued >= 0)) throw new IllegalStateException("Wrong plugin registration mode");
  }

  static void check(boolean indexed, boolean fr) {
    if (indexed != partitioned) throw new IllegalStateException("Wrong resource selection mode");
    check(fr);
  }

  private static boolean init(MethodModel method) {
    return method.methodName().equalsString("init") && method.methodType().equalsString("(Ljava/util/Map;)V");
  }

  private static Object operation(Instruction op) {
    return op instanceof InvokeInstruction i
        ? List.of(i.opcode(), i.owner().asSymbol(), i.name().stringValue(), i.type().stringValue()) : op.opcode();
  }

  /** Consume the current ResourceLoaderState after StartupDevice, with or without a window. */
  public static byte[] apply(byte[] input, boolean indexed, boolean fr) {
    return apply(input, indexed ? HERE : null, fr);
  }

  // The runner wraps partition with timing and an independent identity check.
  public static byte[] apply(byte[] input, ClassDesc priority, boolean fr) {
    if (priority == null && !fr) return input;
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(StartupDevice.RESOURCES))
      throw new IllegalArgumentException("Expected ResourceLoaderState");
    Instruction[] previous = new Instruction[2];
    var expected = new ArrayList<Object>();
    int[] sites = {0, 0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(PluginOrder::init, (b, e) -> {
      if (!(e instanceof Instruction op)) {
        b.with(e);
        return;
      }
      if (priority != null && op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
          && i.owner().asInternalName().equals("java/util/List") && i.name().equalsString("removeAll")
          && i.type().equalsString("(Ljava/util/Collection;)Z")) {
        sites[1]++;
        b.invokestatic(priority, "partition", MethodTypeDesc.ofDescriptor(PARTITION));
        expected.add(List.of(Opcode.INVOKESTATIC, priority, "partition", PARTITION));
      } else if (fr && scriptCall(previous[0], "Õ00000", "()V")
          && scriptCall(previous[1], "Ó00000", "()Ljava/util/Set;")
          && op instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
          && i.owner().asInternalName().equals("java/util/Set") && i.name().equalsString("iterator")
          && i.type().equalsString("()Ljava/util/Iterator;")) {
        sites[0]++;
        b.invokestatic(HERE, "plugins", MethodTypeDesc.ofDescriptor(TYPE));
        expected.add(List.of(Opcode.INVOKESTATIC, HERE, "plugins", TYPE));
      } else {
        b.with(e);
        expected.add(operation(op));
      }
      previous[0] = previous[1];
      previous[1] = op;
    }));
    // Preserve all other calls and opcodes, including the window policy, priority selection and PP scope.
    var result = cf.parse(out);
    var actual = result.methods().stream().filter(PluginOrder::init).findFirst().orElseThrow().code().orElseThrow()
        .elementStream().filter(Instruction.class::isInstance).map(e -> operation((Instruction) e)).toList();
    if (sites[1] != (priority == null ? 0 : 1)) throw new IllegalStateException("Unrecognised resource selection");
    if (sites[0] != (fr ? 1 : 0) || StartupDevice.omittedLoadingCalls(result) != 5 || !expected.equals(actual))
      throw new IllegalStateException("Unexpected RC10 plugin registration");
    return out;
  }

  // In RC10 the selected ArrayList is a subsequence filtered on the entry enum.
  // Entries have identity equality. Repeated references are either all selected or all
  // retained. Leave addAll(0, chosen) and the original selection intact.
  public static boolean partition(List<Object> all, Collection<?> chosen) {
    if (partitioned) throw new IllegalStateException("Unexpected second queue");
    partitioned = true;
    if (!(all instanceof ArrayList && chosen instanceof ArrayList<?> list))
      throw new IllegalStateException("Unexpected RC10 lists");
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

  private static boolean scriptCall(Instruction instruction, String name, String descriptor) {
    return instruction instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
        && i.owner().asInternalName().equals("com/fs/starfarer/loading/scripts/ScriptStore")
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  public static Iterator<String> plugins(Set<String> plugins) throws ReflectiveOperationException {
    if (queued >= 0) throw new IllegalStateException("Repeated plugin registration");
    // RC10 retains a copy of every queued name for script reloads. The worker consumes
    // a different list. Leave both intact, including the order of plain script loading.
    var history = Class.forName("com.fs.starfarer.loading.scripts.ScriptStore").getDeclaredField("õ00000");
    history.setAccessible(true);
    var names = (List<?>) history.get(null);
    var result = frOrder(names, plugins);
    registered = result.size();
    queued = names.size();
    return result.iterator();
  }

  public static List<String> frOrder(List<?> names, Set<String> plugins) {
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
}
