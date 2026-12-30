import java.lang.instrument.*;
import java.lang.classfile.*;
public final class RayAgent {
  static boolean confirmed;
  public static void premain(String s, Instrumentation inst) {
    ContourFilter.register(inst);
    RayCells.register(inst, true);
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> previous, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        if (name.equals(RayCells.RAYS)) {
          int ours = 0, theirs = 0, grid = 0;
          for (var m : ClassFile.of().parse(input).methods()) if (m.code().isPresent()) {
            for (var e : m.code().get()) if (e instanceof java.lang.classfile.instruction.InvokeInstruction i) {
              if (i.owner().asInternalName().equals("RayCells") && i.name().equalsString("query")) ours++;
              if (i.owner().asInternalName().equals("ContourFilter") && i.name().equalsString("query")) theirs++;
              if (i.owner().asInternalName().equals(RayCells.GRID) && i.name().equalsString("getCheckIterator")) grid++;
            }
          }
          confirmed = ours == 1 && theirs == 1 && grid == 1;
        }
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    });
  }
}
