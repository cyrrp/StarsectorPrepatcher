import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.loading.SpecStore;
import com.fs.starfarer.loading.specs.HullVariantSpec;
import com.fs.starfarer.loading.specs.P;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.AccessFlag;
import java.security.ProtectionDomain;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Caymon's Ship Pack 1.2.6. Avoid copying the RC10 registry on every fleet member update.
 * When any D-mod can match, preserve the complete Kotlin filter and callback order. */
public final class DmodIndex implements ClassFileTransformer {
  static final String TARGET = "data/skills/VeteranStandard$Companion";
  private static final String API = "com/fs/starfarer/api/";
  private static final String VARIANT = API + "combat/ShipVariantAPI";
  private static final String REAPPLY =
      "(L" + VARIANT + ";L" + API + "combat/ShipAPI$HullSize;L" + API + "combat/MutableShipStatsAPI;)V";
  private static final MethodTypeDesc SOURCE =
      MethodTypeDesc.ofDescriptor("(L" + API + "SettingsAPI;L" + VARIANT + ";)Ljava/lang/Iterable;");
  private static volatile Throwable failure;
  private static volatile boolean installed;
  private static final Class<?> VALUES = new LinkedHashMap<>().values().getClass();
  private static long owner;
  private static Index index;
  private static int empty, scans, fallback;
  static int noDmods;
  private static final boolean TRACE = Boolean.getBoolean("traceCallers");
  static int withEffects, effects;

  static void register(Instrumentation inst) {
    owner = Thread.currentThread().threadId();
    inst.addTransformer(new DmodIndex());
  }

  static void report() {
    index = null;
    if (failure != null) throw new IllegalStateException("Veteran Standard adapter failed", failure);
    if (installed) System.out.printf("[Campaign] Veteran Standard empty=%d scans=%d fallback=%d noDmods=%d%n", empty,
        scans, fallback, noDmods);
    if (installed && TRACE)
      System.out.printf("[Campaign] Veteran Standard withEffects=%d effects=%d%n", withEffects, effects);
  }

  // Count attempted effects just before the original invokeinterface, including a throwing
  // effect. The flag belongs to the method frame so nested variants cannot affect it.
  public static int traceEffect(int seen) {
    if (seen == 0) withEffects++;
    effects++;
    return 1;
  }

  // Neither registry keys nor variant.getHullMods() are the Kotlin filter's input.
  // Match by each live P.getId(), allowing keys that differ from the spec's current ID.
  private static final class Index {
    final Object[] values, scratch;
    final String[] ids;
    final HashMap<String, P> byId = new HashMap<>();

    private Index(Collection<?> registry) {
      values = registry.toArray();
      scratch = new Object[values.length];
      ids = new String[values.length];
    }

    static Index capture(Collection<?> registry) {
      var index = new Index(registry);
      for (int i = 0; i < index.values.length; i++) {
        Object value = index.values[i];
        if (value == null || value.getClass() != P.class) return null;
        P spec = (P) value;
        String id = spec.getId();
        if (id == null || index.byId.put(id, spec) != null) return null;
        index.ids[i] = id;
      }
      return index;
    }

    boolean matches(Collection<?> registry) {
      if (registry.size() != values.length || registry.toArray(scratch) != scratch) return false;
      for (int i = 0; i < values.length; i++) {
        if (scratch[i] != values[i] || ((P) scratch[i]).getId() != ids[i]) return false;
      }
      return true;
    }

    boolean noEffect(Set<?> mods) {
      for (Object value : mods) {
        if (!(value instanceof String id)) return false;
        P spec = byId.get(id);
        if (spec != null && spec.hasTag("dmod")) return false;
      }
      return true;
    }
  }

  private static boolean noEffect(Collection<?> registry, Set<?> mods) {
    if (Thread.currentThread().threadId() != owner || registry.getClass() != VALUES
        || mods.getClass() != LinkedHashSet.class)
      return false;
    if (index == null) {
      index = Index.capture(registry);
      return index != null && index.noEffect(mods);
    }
    // A stale positive can only request the original Kotlin loop. Prove a negative
    // using fresh tag reads and a full reference and ID comparison before skipping it.
    if (!index.noEffect(mods)) return false;
    if (index.matches(registry)) return true;
    index = null;
    return false;
  }

  public static Iterable<?> specs(SettingsAPI settings, ShipVariantAPI variant) {
    if (settings.getClass().getName().equals("com.fs.starfarer.settings.StarfarerSettings$1")
        && settings.getClass().getClassLoader() == SpecStore.class.getClassLoader()
        && variant.getClass() == HullVariantSpec.class) {
      // RC10's getter returns the permaMods field. No plugin runs between the guard
      // and the Kotlin loop. Exact P.hasTag reads its private HashSet.
      Set<?> mods = variant.getPermaMods();
      if (mods.isEmpty()) {
        empty++;
        return List.of();
      }
      Collection<?> registry = SpecStore.o00000(P.class);
      if (noEffect(registry, mods)) {
        noDmods++;
        return List.of();
      }
      scans++;
      // The Kotlin filter snapshots matching objects before the first effect and
      // reads their current IDs again for each permaMod. Neither is safe to cache.
      return registry;
    }
    fallback++;
    return settings.getAllHullModSpecs();
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      var method =
          model
              .methods().stream().filter(m -> m.methodName().equalsString("reapplyDmods")
                  && m.methodType().equalsString(REAPPLY) && !m.flags().has(AccessFlag.STATIC))
              .findFirst().orElseThrow();
      var code = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
          .map(Instruction.class::cast).toList();
      var calls = code.stream().filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
          .filter(i -> i.owner().asInternalName().startsWith(API))
          .map(i -> i.owner().asInternalName().substring(API.length()) + "." + i.name()).toList();
      if (!calls.equals(List.of("combat/ShipVariantAPI.hasTag", "combat/ShipVariantAPI.addTag", "Global.getSettings",
          "SettingsAPI.getAllHullModSpecs", "loading/HullModSpecAPI.hasTag", "combat/ShipVariantAPI.getPermaMods",
          "loading/HullModSpecAPI.getId", "Global.getSettings", "SettingsAPI.getHullModSpec",
          "loading/HullModSpecAPI.getEffect", "combat/HullModEffect.applyEffectsBeforeShipCreation",
          "combat/ShipVariantAPI.removeTag")))
        throw new IllegalStateException("Unexpected reapplyDmods API flow " + calls);
      int[] count = {0}, offset = {0}, seen = {-1};
      byte[] result = cf.transformClass(model, ClassTransform.transformingMethodBodies(m -> m == method, (cb, e) -> {
        if (e instanceof Instruction) offset[0]++;
        if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
            && i.owner().asInternalName().equals(API + "SettingsAPI") && i.name().equalsString("getAllHullModSpecs")
            && i.type().equalsString("()Ljava/util/List;")) {
          int at = offset[0] - 1;
          if (code.get(at + 1).opcode() != Opcode.DUP || !(code.get(at + 2) instanceof ConstantInstruction k)
              || !"getAllHullModSpecs(...)".equals(k.constantValue())
              || !(code.get(at + 3) instanceof InvokeInstruction check) || check.opcode() != Opcode.INVOKESTATIC
              || !check.owner().asInternalName().equals("kotlin/jvm/internal/Intrinsics")
              || !check.name().equalsString("checkNotNullExpressionValue")
              || !check.type().equalsString("(Ljava/lang/Object;Ljava/lang/String;)V")
              || !(code.get(at + 4) instanceof TypeCheckInstruction cast) || cast.opcode() != Opcode.CHECKCAST
              || !cast.type().asInternalName().equals("java/lang/Iterable"))
            throw new IllegalStateException("Expected Kotlin Iterable filter");
          cb.aload(1).invokestatic(ClassDesc.of("DmodIndex"), "specs", SOURCE);
          if (TRACE) {
            seen[0] = cb.allocateLocal(TypeKind.INT);
            cb.iconst_0().istore(seen[0]);
          }
          count[0]++;
        } else if (TRACE && e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKEINTERFACE
            && i.owner().asInternalName().equals(API + "combat/HullModEffect")
            && i.name().equalsString("applyEffectsBeforeShipCreation")) {
              if (seen[0] < 0) throw new IllegalStateException("Effect before hullmod collection");
              cb.iload(seen[0])
                  .invokestatic(ClassDesc.of("DmodIndex"), "traceEffect", MethodTypeDesc.ofDescriptor("(I)I"))
                  .istore(seen[0]).with(e);
            } else
          cb.with(e);
      }));
      if (count[0] != 1) throw new IllegalStateException("Veteran Standard sites " + count[0]);
      installed = true;
      return result;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }
}
