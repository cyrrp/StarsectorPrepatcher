import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.*;
import java.lang.instrument.*;
import java.lang.invoke.*;
import java.lang.reflect.Proxy;
import java.security.ProtectionDomain;
import java.util.*;

public final class DmodCheck {
  public static final class Agent {
    private static Instrumentation instrumentation;
    public static void premain(String args, Instrumentation inst) {
      instrumentation = inst;
      inst.addTransformer(new ClassFileTransformer() {
        public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain,
            byte[] raw) {
          if (name == null || !name.startsWith("com/fs/")) return null;
          return com.starsector.prepatcher.agent.RepairFixture.apply(name, raw);
        }
      });
    }
  }

  private static MethodHandle load(byte[] bytes) throws Exception {
    var type = new ClassLoader(DmodCheck.class.getClassLoader()) {
      Class<?> load() {
        return defineClass(DmodIndex.TARGET.replace('/', '.'), bytes, 0, bytes.length);
      }
    }.load();
    var ctor = type.getDeclaredConstructor();
    ctor.setAccessible(true);
    var signature =
        MethodType.methodType(void.class, ShipVariantAPI.class, ShipAPI.HullSize.class, MutableShipStatsAPI.class);
    return MethodHandles.lookup().findVirtual(type, "reapplyDmods", signature).bindTo(ctor.newInstance());
  }

  private static P add(String id, boolean dmod) {
    var spec = new P();
    spec.setId(id);
    if (dmod) spec.addTag("dmod");
    SpecStore.o00000(P.class, id, spec);
    return spec;
  }

  private static final String TAG = "sc_applied_dmods_this_frame";

  private static void callbacks(MethodHandle method, MutableShipStatsAPI stats) throws Throwable {
    SpecStore.o00000(P.class).clear();
    var variant = new HullVariantSpec("test", new O00o("test"));
    var first = add("first", true);
    var second = add("second", true);
    var ordinary = add("ordinary", false);
    var late = add("late", false);
    var alias = add("alias", true);
    var effects = new ArrayList<String>();
    var sentinel = new IllegalStateException("Effect failure");
    var plugin = new BaseHullMod() {
      @Override
      public void applyEffectsBeforeShipCreation(ShipAPI.HullSize size, MutableShipStatsAPI received, String id) {
        if (size != null || received != stats || !variant.hasTag(TAG)) throw new AssertionError(id);
        effects.add(id);
        if (id.equals("first")) {
          second.getTags().remove("dmod"); // The original still invokes second this pass.
          ordinary.addTag("dmod");
          alias.setId("late"); // The original re-reads IDs, then looks up "late" by key.
          try {
            method.invoke(variant, null, stats);
          } // Guarded re-entry.
          catch (Throwable t) {
            throw new AssertionError(t);
          }
        } else if (id.equals("ordinary")) throw sentinel;
      }
    };
    var field = P.class.getDeclaredField("OO0000");
    field.setAccessible(true);
    for (var spec : List.of(first, second, ordinary, late, alias)) field.set(spec, plugin);
    variant.getPermaMods().addAll(List.of("missing", "first", "ordinary", "second", "late"));
    method.invoke(variant, null, stats);
    if (!effects.equals(List.of("first", "second", "late")) || variant.hasTag(TAG)) throw new AssertionError(effects);
    effects.clear();
    try {
      method.invoke(variant, null, stats);
      throw new AssertionError("Swallowed exception");
    } catch (IllegalStateException thrown) {
      if (thrown != sentinel) throw thrown;
    }
    if (!effects.equals(List.of("first", "ordinary")) || !variant.hasTag(TAG)) throw new AssertionError(effects);
  }

  private static void mutations(MethodHandle method, MutableShipStatsAPI stats, boolean fast) throws Throwable {
    var registry = SpecStore.o00000(P.class);
    registry.clear();
    var variant = new HullVariantSpec("test", new O00o("test"));
    var calls = new ArrayList<String>();
    var target = add("target", false);
    var other = add("other", false);
    var effect = P.class.getDeclaredField("OO0000");
    effect.setAccessible(true);
    var plugin = new BaseHullMod() {
      @Override
      public void applyEffectsBeforeShipCreation(ShipAPI.HullSize size, MutableShipStatsAPI received, String id) {
        if (received != stats || !variant.hasTag(TAG)) throw new AssertionError(id);
        calls.add(id);
      }
    };
    effect.set(target, plugin);
    variant.getPermaMods().add("target");
    var tags = target.getTags();
    int before = DmodIndex.noDmods;
    for (int i = 0; i < 3; i++) method.invoke(variant, null, stats);
    if (!calls.isEmpty() || fast && DmodIndex.noDmods == before) throw new AssertionError("ordinary");
    tags.add("dmod");
    method.invoke(variant, null, stats);
    tags.clear();
    method.invoke(variant, null, stats);
    if (!calls.equals(List.of("target"))) throw new AssertionError("live tags " + calls);
    other.addTag("dmod");
    other.setId("target"); // Two distinct specs can expose the same live ID.
    method.invoke(variant, null, stats);
    target.setId("renamed");
    method.invoke(variant, null, stats);
    other.setId("other");
    for (int i = 0; i < 3; i++) method.invoke(variant, null, stats);
    if (calls.size() != 3) throw new AssertionError("alias " + calls);
    registry.clear();
    var replacement = add("target", true);
    effect.set(replacement, plugin);
    add("other", false);
    method.invoke(variant, null, stats);
    if (calls.size() != 4) throw new AssertionError("same size " + calls);
    registry.clear();
    var custom = new P() {
      @Override
      public boolean hasTag(String tag) {
        calls.add(tag);
        return false;
      }
    };
    custom.setId("target");
    SpecStore.o00000(P.class, "target", custom);
    add("other", false);
    for (int i = 0; i < 2; i++) method.invoke(variant, null, stats);
    if (!calls.equals(List.of("target", "target", "target", "target", "dmod", "dmod")) || variant.hasTag(TAG))
      throw new AssertionError("custom " + calls);
  }

  private record Cost(long bytes, long nanos) {
  }
  private static Cost run(MethodHandle method, ShipVariantAPI variant, MutableShipStatsAPI stats, int iterations)
      throws Throwable {
    var meter = (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
    var bytes = meter.getCurrentThreadAllocatedBytes();
    var nanos = meter.getCurrentThreadCpuTime();
    for (int i = 0; i < iterations; i++) method.invokeExact(variant, (ShipAPI.HullSize) null, stats);
    nanos = meter.getCurrentThreadCpuTime() - nanos;
    bytes = meter.getCurrentThreadAllocatedBytes() - bytes;
    if (variant.hasTag(TAG)) throw new AssertionError("Stale recursion guard");
    return new Cost(bytes / iterations, nanos / iterations);
  }

  private static void compare(MethodHandle vanilla, MethodHandle fast, ShipVariantAPI variant,
      MutableShipStatsAPI stats) throws Throwable {
    for (var method : List.of(vanilla, fast)) run(method, variant, stats, 2000);
    var a = run(vanilla, variant, stats, 4000);
    var b = run(fast, variant, stats, 4000);
    System.out.printf("permaMods=%d bytes/call=%d->%d cpuNs/call=%d->%d%n", variant.getPermaMods().size(), a.bytes(),
        b.bytes(), a.nanos(), b.nanos());
    if (b.bytes() >= a.bytes() / 4) throw new AssertionError("Registry copy remained");
  }

  public static void main(String[] args) throws Throwable {
    var ctor = Class.forName("com.fs.starfarer.settings.StarfarerSettings$1").getDeclaredConstructor();
    ctor.setAccessible(true);
    Global.setSettings((SettingsAPI) ctor.newInstance());
    var variant = new HullVariantSpec("test", new O00o("test"));
    byte[] bytes;
    try (var in = DmodCheck.class.getResourceAsStream("/" + DmodIndex.TARGET + ".class")) {
      bytes = Objects.requireNonNull(in).readAllBytes();
    }
    var vanilla = load(bytes);
    DmodIndex.register(Agent.instrumentation);
    var fast = load(bytes);
    var stats = (MutableShipStatsAPI) Proxy.newProxyInstance(DmodCheck.class.getClassLoader(),
        new Class<?>[]{MutableShipStatsAPI.class}, (p, m, a) -> {
          throw new AssertionError(m);
        });
    callbacks(vanilla, stats);
    callbacks(fast, stats);
    boolean trace = Boolean.getBoolean("traceCallers");
    if (DmodIndex.withEffects != (trace ? 2 : 0) || DmodIndex.effects != (trace ? 5 : 0))
      throw new AssertionError("Wrong effect counts");
    SpecStore.o00000(P.class).clear();
    for (int i = 0; i < 2048; i++) add("spec" + i, i < 32);
    var settings = Global.getSettings();
    var raw = settings.getAllHullModSpecs();
    if (raw.size() != 2048 || !new ArrayList<>(SpecStore.o00000(P.class)).equals(raw))
      throw new AssertionError("Registry layout");
    compare(vanilla, fast, variant, stats);
    variant.getPermaMods().addAll(List.of("spec99", "unknown"));
    compare(vanilla, fast, variant, stats);
    if (DmodIndex.withEffects != (trace ? 2 : 0) || DmodIndex.effects != (trace ? 5 : 0))
      throw new AssertionError("Empty or ordinary permanent mods counted as D-mods");
    var custom = (SettingsAPI) Proxy.newProxyInstance(DmodCheck.class.getClassLoader(),
        new Class<?>[]{SettingsAPI.class}, (p, m, a) -> {
          if (m.getName().equals("getAllHullModSpecs")) return raw;
          throw new AssertionError(m);
        });
    if (DmodIndex.specs(custom, variant) != raw) throw new AssertionError("Custom settings");
    var other = (ShipVariantAPI) Proxy.newProxyInstance(DmodCheck.class.getClassLoader(),
        new Class<?>[]{ShipVariantAPI.class}, (p, m, a) -> {
          throw new AssertionError(m);
        });
    if (!(DmodIndex.specs(settings, other) instanceof List<?> list) || !list.equals(raw))
      throw new AssertionError("Custom variant");
    mutations(vanilla, stats, false);
    mutations(fast, stats, true);
    if (trace && (DmodIndex.withEffects != 6 || DmodIndex.effects != 9))
      throw new AssertionError("Unexpected mutation trace");
    DmodIndex.report();
  }
}
