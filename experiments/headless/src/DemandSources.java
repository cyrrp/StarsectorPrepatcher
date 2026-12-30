import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import com.fs.starfarer.api.combat.MutableStat;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;

/** Only the transient list consumed by getCandidates. Preserve getSources() for other callers. */
public final class DemandSources {
  static final String EVENT = "data/kaysaar/aotd/tot/events/AoTDTradeDemandEvent";
  private static final String COMMODITY = "data/kaysaar/aotd/tot/scripts/commoditydata/";
  static final String DATA = COMMODITY + "AoTDAdditionalProdData";
  private static final String BINARY = DATA.replace('/', '.');
  private static final String BASE = "com/fs/starfarer/api/combat/MutableStatWithTempMods";
  private static volatile ClassLoader dataLoader;
  private static volatile boolean installed;
  static long empty, cold, populated, other;

  private static final class Field {
    static final VarHandle FLAT;
    static {
      try {
        FLAT = MethodHandles.privateLookupIn(MutableStat.class, MethodHandles.lookup()).findVarHandle(MutableStat.class,
            "flatMods", LinkedHashMap.class);
      } catch (ReflectiveOperationException e) {
        throw new ExceptionInInitializerError(e);
      }
    }
  }

  public static boolean empty(Object data) {
    if (!(data instanceof MutableStat stat) || !data.getClass().getName().equals(BINARY) || dataLoader == null
        || data.getClass().getClassLoader() != dataLoader) {
      other++;
      return false;
    }
    // The public AoTD getter exposes a FlatView and schedules work. The original
    // getSources instead calls super.getFlatMods(), materializing a map if absent.
    var map = (LinkedHashMap<?, ?>) Field.FLAT.get(stat);
    if (map == null) cold++;
    else if (map.getClass() != LinkedHashMap.class) other++;
    else if (!map.isEmpty()) populated++;
    else {
      empty++;
      return true;
    }
    return false;
  }

  private static boolean call(CodeElement e, Opcode op, String owner, String name, String descriptor) {
    return e instanceof InvokeInstruction i && i.opcode() == op && i.owner().asInternalName().equals(owner)
        && i.name().equalsString(name) && i.type().equalsString(descriptor);
  }

  private static List<Instruction> instructions(MethodModel m) {
    return m.code().orElseThrow().elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast)
        .toList();
  }

  static void observe(ClassLoader loader, byte[] input) {
    var model = ClassFile.of().parse(input);
    var m = model.methods().stream().filter(method -> method.methodName().equalsString("getSources")
        && method.methodType().equalsString("()Ljava/util/List;")).findFirst().orElseThrow();
    var ops = instructions(m);
    if (!model.thisClass().asInternalName().equals(DATA)
        || !model.superclass().orElseThrow().asInternalName().equals(BASE) || ops.size() != 7
        || !(ops.get(0) instanceof NewObjectInstruction create)
        || !create.className().asInternalName().equals("java/util/ArrayList") || ops.get(1).opcode() != Opcode.DUP
        || ops.get(2).opcode() != Opcode.ALOAD_0
        || !call(ops.get(3), Opcode.INVOKESPECIAL, BASE, "getFlatMods", "()Ljava/util/HashMap;")
        || !call(ops.get(4), Opcode.INVOKEVIRTUAL, "java/util/HashMap", "keySet", "()Ljava/util/Set;")
        || !call(ops.get(5), Opcode.INVOKESPECIAL, "java/util/ArrayList", "<init>", "(Ljava/util/Collection;)V")
        || ops.get(6).opcode() != Opcode.ARETURN)
      throw new IllegalStateException("Unknown AoTD demand source getter");
    dataLoader = loader;
  }

  static byte[] apply(ClassLoader loader, byte[] input) {
    var cf = ScriptHierarchy.reader(loader);
    var model = cf.parse(input);
    if (!model.thisClass().asInternalName().equals(EVENT)) throw new IllegalArgumentException();
    var m = model.methods().stream().filter(method -> method.methodName().equalsString("getCandidates")
        && method.methodType().equalsString("(I)Ljava/util/List;")).findFirst().orElseThrow();
    var ops = instructions(m);
    int[] count = {0}, index = {0};
    var output = cf.transformClass(model, ClassTransform.transformingMethodBodies(m::equals, (cb, e) -> {
      if (!(e instanceof Instruction)) {
        cb.with(e);
        return;
      }
      int at = index[0]++;
      if (!call(e, Opcode.INVOKEVIRTUAL, DATA, "getSources", "()Ljava/util/List;")) {
        cb.with(e);
        return;
      }
      if (!(ops.get(at - 1) instanceof FieldInstruction f) || f.opcode() != Opcode.GETFIELD
          || !f.owner().asInternalName().equals(COMMODITY + "AoTDSupplyDemandData")
          || !f.name().equalsString("additionalDemand") || !f.type().equalsString("L" + DATA + ";")
          || !call(ops.get(at + 1), Opcode.INVOKEINTERFACE, "java/util/Set", "addAll", "(Ljava/util/Collection;)Z")
          || ops.get(at + 2).opcode() != Opcode.POP)
        throw new IllegalStateException("Unknown AoTD demand union");
      cb.dup()
          .invokestatic(ClassDesc.of("DemandSources"), "empty", MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;)Z"))
          .ifThenElse(hit -> hit.pop().invokestatic(ClassDesc.of("java.util.Collections"), "emptyList",
              MethodTypeDesc.ofDescriptor("()Ljava/util/List;")), miss -> miss.with(e));
      count[0]++;
    }));
    if (count[0] != 1) throw new IllegalStateException("AoTD demand source sites " + count[0]);
    installed = true;
    return output;
  }

  static void report() {
    if (!installed || dataLoader == null) throw new IllegalStateException("Incomplete AoTD demand source hook");
    System.out.printf("[DemandSources] empty=%d cold=%d populated=%d other=%d%n", empty, cold, populated, other);
  }
}
