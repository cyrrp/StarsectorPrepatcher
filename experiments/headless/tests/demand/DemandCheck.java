import com.fs.starfarer.api.combat.MutableStat;
import data.kaysaar.aotd.tot.scripts.commoditydata.AoTDAdditionalProdData;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.*;
import java.util.*;

public final class DemandCheck {
  private static byte[] read(String name) throws Exception {
    try (var in = DemandCheck.class.getResourceAsStream("/" + name + ".class")) {
      return Objects.requireNonNull(in).readAllBytes();
    }
  }

  // Extract the exact instructions between additionalDemand and the discarded addAll result.
  // The full method requires a running sector. This fragment needs only its two stack inputs.
  private static MethodHandle union(byte[] input) throws Exception {
    var cf = ClassFile.of();
    var body = cf.parse(input).methods().stream()
        .filter(m -> m.methodName().equalsString("getCandidates") && m.methodType().equalsString("(I)Ljava/util/List;"))
        .findFirst().orElseThrow().code().orElseThrow();
    var type = MethodType.methodType(void.class, Set.class, AoTDAdditionalProdData.class);
    var bytes = cf.build(ClassDesc.of("Union"),
        c -> c.withMethodBody("run", MethodTypeDesc.ofDescriptor(type.descriptorString()), ClassFile.ACC_STATIC, b -> {
          b.aload(0).aload(1);
          boolean started = false, added = false;
          for (var e : body) {
            if (e instanceof FieldInstruction f && f.name().equalsString("additionalDemand")) started = true;
            else if (started && (e instanceof Instruction || e instanceof LabelTarget)) {
              b.with(e);
              if (e instanceof InvokeInstruction i && i.name().equalsString("addAll")) added = true;
              if (added && e instanceof Instruction i && i.opcode() == Opcode.POP) {
                b.return_();
                return;
              }
            }
          }
          throw new AssertionError("Missing source union");
        }));
    var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
    return lookup.findStatic(lookup.lookupClass(), "run", type);
  }

  private static void run(MethodHandle union) throws Throwable {
    var data = new AoTDAdditionalProdData();
    var flat = MutableStat.class.getDeclaredField("flatMods");
    var view = AoTDAdditionalProdData.class.getDeclaredField("exposedFlatMap");
    flat.setAccessible(true);
    view.setAccessible(true);
    Set<String> out = new LinkedHashSet<>(List.of("order"));
    if (flat.get(data) != null) throw new AssertionError("Expected cold map");
    union.invokeExact(out, data);
    if (flat.get(data) == null) throw new AssertionError("Skipped lazy initialization");
    union.invokeExact(out, data);
    var map = new LinkedHashMap<String, MutableStat.StatMod>();
    map.put("b", null);
    map.put("order", null);
    map.put("a", null);
    flat.set(data, map);
    union.invokeExact(out, data);
    map.clear();
    union.invokeExact(out, data);
    if (view.get(data) != null) throw new AssertionError("Exposed flat modifiers");
    var custom = new LinkedHashMap<String, MutableStat.StatMod>() {
      @Override
      public boolean isEmpty() {
        throw new AssertionError("custom isEmpty");
      }
      @Override
      public Set<String> keySet() {
        return Set.of("custom");
      }
    };
    flat.set(data, custom);
    union.invokeExact(out, data);
    AoTDAdditionalProdData override = new AoTDAdditionalProdData() {
      @Override
      public List<String> getSources() { return List.of("override"); }
    };
    flat.set(override, map);
    union.invokeExact(out, override);
    if (!new ArrayList<>(out).equals(List.of("order", "b", "a", "custom", "override"))) throw new AssertionError(out);
  }

  public static void main(String[] args) throws Throwable {
    var loader = DemandCheck.class.getClassLoader();
    DemandSources.observe(loader, read(DemandSources.DATA));
    byte[] raw = read(DemandSources.EVENT);
    byte[] fast = DemandSources.apply(loader, raw);
    var errors = ClassFile.of().verify(fast);
    if (!errors.isEmpty()) throw errors.getFirst();
    run(union(raw));
    run(union(fast));
    DemandSources.report();
    if (DemandSources.empty != 2 || DemandSources.cold != 1 || DemandSources.populated != 1 || DemandSources.other != 2)
      throw new AssertionError("Unexpected branch counts");
  }
}
