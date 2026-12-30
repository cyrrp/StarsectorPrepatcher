import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.List;

/** RC10 combat, matching FR 1.1.1's weapon threshold while fragments are fading. */
public final class SwarmCompatibility implements ClassFileTransformer {
  static final String TARGET = "com/fs/starfarer/api/impl/combat/threat/RoilingSwarmEffect";
  private static final String PICKER = "com/fs/starfarer/api/util/WeightedRandomPicker";
  private static final String LIST = "Ljava/util/List;";
  private static volatile Throwable failure;
  private static volatile boolean applied;

  static void register(Instrumentation inst) {
    inst.addTransformer(new SwarmCompatibility());
    for (var type : inst.getAllLoadedClasses()) {
      if (!applied && type.getName().equals(TARGET.replace('/', '.')))
        throw new IllegalStateException("Swarm loaded before compatibility registration");
    }
  }

  static void report() {
    if (failure != null) throw new IllegalStateException("Swarm compatibility failed", failure);
    System.out.println("[Probe] Swarm count " + (applied ? "includes fading fragments" : "class not loaded"));
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name)) return null;
    try {
      var result = apply(input);
      applied = true;
      return result;
    } catch (RuntimeException | LinkageError e) {
      failure = e;
      e.printStackTrace();
      return null;
    }
  }

  private static boolean call(Instruction i, String owner, String name, String descriptor) {
    return i instanceof InvokeInstruction c && c.owner().asInternalName().equals(owner) && c.name().equalsString(name)
        && c.type().equalsString(descriptor);
  }

  static byte[] apply(byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var count = model.methods().stream()
        .filter(m -> m.methodName().equalsString("getNumActiveMembers") && m.methodType().equalsString("()I"))
        .findFirst().orElseThrow();
    var code = count.code().orElseThrow();
    var ops = code.elementStream().filter(Instruction.class::isInstance).map(Instruction.class::cast).toList();
    if (!model.thisClass().asInternalName().equals(TARGET)
        || model.fields().stream()
            .noneMatch(f -> f.fieldName().equalsString("members")
                && f.fieldType().equalsString(LIST) && !f.flags().has(java.lang.reflect.AccessFlag.STATIC))
        || !code.exceptionHandlers().isEmpty()
        || !ops.stream().map(Instruction::opcode).toList()
            .equals(List.of(Opcode.ALOAD_0, Opcode.ICONST_0, Opcode.ICONST_0, Opcode.INVOKEVIRTUAL,
                Opcode.INVOKEVIRTUAL, Opcode.INVOKEINTERFACE, Opcode.IRETURN))
        || !call(ops.get(3), TARGET, "getPicker", "(ZZ)L" + PICKER + ";")
        || !call(ops.get(4), PICKER, "getItems", "()" + LIST) || !call(ops.get(5), "java/util/List", "size", "()I"))
      throw new IllegalStateException("Unexpected RC10 swarm counter");

    // Replace only the count's source list. The actual picker and despawn logic still
    // exclude fading members. Other methods remain available for SimulationRandomCalls.
    return cf.transformClass(model,
        ClassTransform.transformingMethods(m -> m == count, MethodTransform.transformingCode((b, e) -> {
          if (e instanceof Instruction i) {
            if (i.opcode() == Opcode.ICONST_0) return;
            if (i.opcode() == Opcode.INVOKEVIRTUAL) {
              if (((InvokeInstruction) i).name().equalsString("getPicker"))
                b.getfield(model.thisClass().asSymbol(), "members", ClassDesc.ofDescriptor(LIST));
              return;
            }
          }
          b.with(e);
        })));
  }
}
