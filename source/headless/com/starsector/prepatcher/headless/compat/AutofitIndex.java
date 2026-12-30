package com.starsector.prepatcher.headless.compat;

import com.fs.starfarer.coreui.refit.auto.SavedVariantData;
import com.fs.starfarer.loading.B;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.O00o;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.security.ProtectionDomain;
import java.util.*;

/**
 * Starship Legends synchronously cleans reputation hullmods from each visible
 * autofit list during onGameLoad. Registry membership, goal/source flags and
 * the base hull relation are stable for this one traversal. Never cache across it.
 */
public final class AutofitIndex implements ClassFileTransformer {
  static final String SAVED = "com/fs/starfarer/coreui/refit/auto/SavedVariantData";
  static final String PLUGIN = "starship_legends/ModPlugin";
  private static final String REGISTRY = "com/fs/starfarer/loading/B";
  private static volatile Throwable failure;
  private static volatile boolean saved, plugin;

  static void check() {
    if (failure != null || (Scope.runs > 0 && !saved))
      throw new IllegalStateException("Incomplete campaign autofit adapter", failure);
  }

  public static void report() {
    check();
    if (plugin && !saved) throw new IllegalStateException("Missing campaign autofit adapter");
    if (plugin) System.out.printf("[Campaign] autofit runs=%d indexed=%d declined=%d%n", Scope.runs, Scope.indexed,
        Scope.declined);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!SAVED.equals(name) && !PLUGIN.equals(name)) return null;
    try {
      var result = adapt(PLUGIN.equals(name), input);
      if (PLUGIN.equals(name)) plugin = true;
      else saved = true;
      return result;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  private static byte[] adapt(boolean wrap, byte[] input) {
    var scope = Scope.class.describeConstable().orElseThrow();
    var done = MethodTypeDesc.ofDescriptor("()V");
    var cf = ClassFile.of();
    int[] count = {0};
    var bytes =
        cf.transformClass(cf.parse(input),
            ClassTransform
                .transformingMethodBodies(
                    m -> m.methodName().equalsString(wrap ? "onGameLoad" : "getStockGoalVariants")
                        && m.methodType().equalsString(wrap ? "(Z)V" : "(Ljava/lang/String;)Ljava/util/List;"),
                    (cb, e) -> {
                      if (e instanceof InvokeInstruction i
                          && i.opcode() == (wrap ? Opcode.INVOKEVIRTUAL : Opcode.INVOKESTATIC)
                          && i.owner().asInternalName().equals(wrap ? PLUGIN : REGISTRY)
                          && i.name().equalsString(wrap ? "removeScripts" : "o00000")
                          && i.type().equalsString(wrap ? "()V" : "()Ljava/util/List;")) {
                        count[0]++;
                        if (wrap) {
                          var start = cb.newLabel();
                          var end = cb.newLabel();
                          var handler = cb.newLabel();
                          var resume = cb.newLabel();
                          cb.invokestatic(scope, "enter", done).labelBinding(start).with(e).labelBinding(end)
                              .invokestatic(scope, "leave", done).goto_(resume).labelBinding(handler)
                              .invokestatic(scope, "leave", done).athrow().labelBinding(resume)
                              .exceptionCatchAll(start, end, handler);
                        } else {
                          cb.aload(0).invokestatic(scope, "ids",
                              MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Ljava/util/List;"));
                        }
                      } else cb.with(e);
                    }));
    if (count[0] != 1) throw new IllegalStateException("Autofit call sites " + count[0]);
    return bytes;
  }

  public static final class Scope {
    static final ThreadLocal<Scope> current = new ThreadLocal<>();
    static int runs, indexed, declined;
    private final Scope outer = current.get();
    private final long start = System.nanoTime();
    private Map<String, List<String>> buckets;
    private boolean unsupported;
    private int misses, size;
    private long offered;

    public static void enter() {
      current.set(new Scope());
    }

    public static void leave() {
      var s = current.get();
      if (s.outer == null) current.remove();
      else current.set(s.outer);
      runs++;
      System.out.printf("[Campaign] autofit misses=%d registry=%d offered=%d cleanupMs=%d%n", s.misses, s.size,
          s.offered, (System.nanoTime() - s.start) / 1_000_000);
    }

    private static boolean directCleanup() {
      // Nested mod callbacks and existing visible slots must not consume this snapshot.
      return StackWalker.getInstance().walk(stream -> {
        var it = stream.skip(2).iterator();
        return next(it, SAVED, "getStockGoalVariants") && next(it, SAVED, "getVisible")
            && next(it, SAVED, "getTargetVariants")
            && next(it, "starship_legends/Util", "removeRepHullmodFromAutoFitGoalVariants")
            && next(it, PLUGIN, "removeScripts") && next(it, PLUGIN, "onGameLoad");
      });
    }

    private static boolean next(Iterator<StackWalker.StackFrame> iter, String owner, String method) {
      if (!iter.hasNext()) return false;
      var f = iter.next();
      return method.equals(f.getMethodName()) && owner.replace('/', '.').equals(f.getClassName());
    }

    private boolean build(List<String> ids) {
      size = ids.size();
      Map<String, List<String>> byHull = new HashMap<>();
      for (String id : ids) {
        // Keep lookup aliases and repeated resolutions in original key order.
        HullVariantSpec v = B.o00000(id);
        if (v == null || v.getClass() != HullVariantSpec.class) return false;
        if (v.isGoalVariant() && v.isStockVariant()) {
          if (v.getHullSpec() == null || v.getHullSpec().getClass() != O00o.class) return false;
          String key = SavedVariantData.getBaseHullId(v.getHullSpec());
          if (key != null) byHull.computeIfAbsent(key, k -> new ArrayList<>()).add(id);
        }
      }
      buckets = byHull;
      indexed++;
      return true;
    }

    public static List<String> ids(String hull) {
      var s = current.get();
      if (s == null || s.unsupported || s.outer != null || !directCleanup()) return B.o00000();
      s.misses++;
      if (s.buckets == null) {
        var all = B.o00000();
        if (!s.build(all)) {
          s.unsupported = true;
          declined++;
          return all;
        }
      }
      // The engine still resolves, checks, sorts and truncates its own results.
      List<String> result = s.buckets.getOrDefault(hull, List.of());
      s.offered += result.size();
      return result;
    }
  }
}
