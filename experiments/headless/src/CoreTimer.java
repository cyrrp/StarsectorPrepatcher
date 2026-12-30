import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Use millisecond time units in the three RC10 consumers. Never transform an LWJGL class. */
final class CoreTimer {
  static final Set<String> CONSUMERS =
      Set.of("com/fs/graphics/util/B", CampaignGuards.GRID, "com/fs/profiler/Profiler");
  private static final Set<String> installed = ConcurrentHashMap.newKeySet();

  static byte[] apply(ClassLoader loader, String name, byte[] input) {
    byte[] out =
        CampaignGuards.GRID.equals(name) ? CampaignGuards.encounterDevice(loader, input, true) : scale(name, input);
    if (!installed.add(name)) throw new IllegalStateException("Duplicate RC10 timer class " + name);
    System.out.println("[CoreTimer] " + name);
    return out;
  }

  private static byte[] scale(String name, byte[] input) {
    var cf = ClassFile.of();
    var model = cf.parse(input);
    int[] calls = {0};
    byte[] out = cf.transformClass(model, ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("<clinit>") && m.methodType().equalsString("()V"), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
              && i.owner().asInternalName().equals("org/lwjgl/Sys") && i.name().equalsString("getTimerResolution")
              && i.type().equalsString("()J")) {
            calls[0]++;
            b.ldc(1000L);
          } else b.with(e);
        }));
    if (!name.equals(model.thisClass().asInternalName()) || calls[0] != 1)
      throw new IllegalStateException("Unexpected RC10 timer site in " + name);
    return out;
  }

  static void check() {
    boolean combat = "combat".equals(System.getProperty("mode")) || Boolean.getBoolean("encounter");
    if (!installed.contains("com/fs/graphics/util/B") || combat && !installed.equals(CONSUMERS))
      throw new IllegalStateException("Missing RC10 timer site " + installed);
  }
}
