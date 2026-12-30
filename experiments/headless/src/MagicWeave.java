import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.reflect.AccessFlag;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListSet;

/** Replace only 1.6.4 queue insertion. All caller-side damage, sprite setup, timers and RNG remain in place. */
final class MagicWeave implements ClassFileTransformer {
  private static final Set<String> targets =
      Set.of("org/magiclib/plugins/MagicRenderPlugin", "org/magiclib/plugins/MagicFakeBeamPlugin",
          "data/scripts/plugins/MagicRenderPlugin", "data/scripts/plugins/MagicFakeBeamPlugin");
  private static final Set<String> installed = new ConcurrentSkipListSet<>();
  private static volatile Throwable failure;
  private static final Map<String, String> bridges = descriptors();

  // Resolving method parameter classes while transforming a plugin would load IntervalUtil
  // recursively and prevent the simulation RNG transformer from seeing its definition.
  private static Map<String, String> descriptors() {
    try (var in = MagicWeave.class.getResourceAsStream("/MagicEvents.class")) {
      var methods = new HashMap<String, String>();
      for (var m : ClassFile.of().parse(Objects.requireNonNull(in).readAllBytes()).methods()) {
        if (m.flags().has(AccessFlag.STATIC) && m.flags().has(AccessFlag.PUBLIC))
          methods.put(m.methodName().stringValue(), m.methodType().stringValue());
      }
      return Map.copyOf(methods);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private record Queue(String field, String data, String bridge) {
  }
  private static final Map<String, Queue> queues =
      Map.of("addSingleframe", new Queue("SINGLEFRAME", "renderData", "single"), "addBattlespace",
          new Queue("BATTLESPACE", "battlespaceData", "battle"), "addObjectspace",
          new Queue("OBJECTSPACE", "objectspaceData", "object"), "addScreenspace",
          new Queue("SCREENSPACE", "screenspaceData", "screen"), "addBeam", new Queue("BEAMS", "fakeBeamData", "beam"));

  static void report() {
    if (failure != null) throw new IllegalStateException("MagicLib queue transform failed", failure);
    if (!installed.isEmpty()) System.out.println("[Probe] MagicLib visual queues detached " + installed);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null || !targets.contains(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      require(name.equals(model.thisClass().asInternalName()));
      Map<String, Integer> counts = new TreeMap<>();
      byte[] out = cf.transformClass(model,
          ClassTransform.transformingMethods(m -> m.methodName().stringValue().startsWith("add"), (mb, e) -> {
            if (!(e instanceof CodeModel body)) {
              mb.with(e);
              return;
            }
            var method = body.parent().orElseThrow();
            String key = method.methodName().stringValue();
            require(queues.containsKey(key) && method.flags().has(AccessFlag.STATIC));
            counts.merge(key, 1, Integer::sum);
            mb.withCode(b -> emit(b, body, name, queues.get(key)));
          }));
      require(counts.equals(name.endsWith("/MagicFakeBeamPlugin") ? Map.of("addBeam", 1)
          : Map.of("addSingleframe", 1, "addBattlespace", 2, "addObjectspace", 2, "addScreenspace", 2)));
      installed.add(name);
      return out;
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      throw problem;
    }
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalStateException("Expected MagicLib 1.6.4 data allocation and List.add");
  }

  private static boolean list(CodeElement e, String owner, Queue queue) {
    return e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC && f.owner().asInternalName().equals(owner)
        && f.name().equalsString(queue.field) && f.type().equalsString("Ljava/util/List;");
  }

  private static void emit(CodeBuilder b, CodeModel body, String owner, Queue queue) {
    var ins = body.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    require(body.exceptionHandlers().isEmpty());
    boolean beam = queue.field.equals("BEAMS");
    int at = 0;
    if (!beam) require(list(ins.get(at++), owner, queue));
    String type = owner + "$" + queue.data;
    require(ins.get(at++) instanceof NewObjectInstruction allocation
        && allocation.className().asInternalName().equals(type));
    require(ins.get(at++).opcode() == Opcode.DUP);
    // Keep the original argument mapping, including short-overload defaults and zero initial time.
    while (ins.get(at) instanceof LoadInstruction || ins.get(at) instanceof ConstantInstruction) b.with(ins.get(at++));
    var constructor = (InvokeInstruction) ins.get(at++);
    require(constructor.opcode() == Opcode.INVOKESPECIAL && constructor.owner().asInternalName().equals(type)
        && constructor.name().equalsString("<init>"));
    if (beam) {
      require(ins.get(at++) instanceof StoreInstruction store && list(ins.get(at++), owner, queue)
          && ins.get(at++) instanceof LoadInstruction load && load.slot() == store.slot());
    }
    require(ins.get(at++) instanceof InvokeInstruction add && add.opcode() == Opcode.INVOKEINTERFACE
        && add.owner().asInternalName().equals("java/util/List") && add.name().equalsString("add")
        && add.type().equalsString("(Ljava/lang/Object;)Z"));
    require(ins.get(at++).opcode() == Opcode.POP && ins.get(at++).opcode() == Opcode.RETURN && at == ins.size());

    String descriptor =
        constructor.type().stringValue().replace("Lorg/magiclib/util/MagicRender$positioning;", "Ljava/lang/Enum;")
            .replace("Ldata/scripts/util/MagicRender$positioning;", "Ljava/lang/Enum;");
    require(descriptor.equals(bridges.get(queue.bridge)));
    b.invokestatic(ClassDesc.of("MagicEvents"), queue.bridge, MethodTypeDesc.ofDescriptor(descriptor)).return_();
  }
}
