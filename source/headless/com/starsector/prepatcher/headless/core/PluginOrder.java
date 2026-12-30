package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.util.*;

/** Optional Fast Rendering registration order for RC10. The normal script loader still runs to completion. */
public final class PluginOrder {
  private static final ClassDesc HERE = PluginOrder.class.describeConstable().orElseThrow();
  private static final String TYPE = "(Ljava/util/Set;)Ljava/util/Iterator;";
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

  private static boolean init(MethodModel method) {
    return method.methodName().equalsString("init") && method.methodType().equalsString("(Ljava/util/Map;)V");
  }

  private static Object operation(Instruction op) {
    return op instanceof InvokeInstruction i
        ? List.of(i.opcode(), i.owner().asSymbol(), i.name().stringValue(), i.type().stringValue()) : op.opcode();
  }

  /** Consume the current ResourceLoaderState after StartupDevice, with or without a window. */
  public static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(StartupDevice.RESOURCES))
      throw new IllegalArgumentException("Expected ResourceLoaderState");
    Instruction[] previous = new Instruction[2];
    var expected = new ArrayList<Object>();
    int[] sites = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(PluginOrder::init, (b, e) -> {
      if (!(e instanceof Instruction op)) {
        b.with(e);
        return;
      }
      if (scriptCall(previous[0], "Õ00000", "()V") && scriptCall(previous[1], "Ó00000", "()Ljava/util/Set;")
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
    if (sites[0] != 1 || StartupDevice.omittedLoadingCalls(result) != 5 || !expected.equals(actual))
      throw new IllegalStateException("Unexpected RC10 plugin registration");
    return out;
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
