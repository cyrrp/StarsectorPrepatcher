import com.starsector.prepatcher.headless.core.IdentityRemoval;
import java.lang.instrument.*;
import java.lang.classfile.ClassFile;
public final class RemovalAgent {
  static boolean apply = Boolean.getBoolean("apply");
  static Instrumentation active;
  static int transformed;
  public static void premain(String args, Instrumentation inst) {
    active = inst;
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> type, java.security.ProtectionDomain domain,
          byte[] input) {
        if (name == null || !name.startsWith("com/fs/")) return null;
        if (name.equals(GridSnapshot.TARGET)) input = GridSnapshot.apply(input);
        if (apply && IdentityRemoval.REPO.equals(name)) {
          try {
            input = IdentityRemoval.apply(input);
            require(ClassFile.of().verify(input).isEmpty());
            transformed++;
            System.out.println("transformed " + name);
          } catch (Throwable ex) {
            ex.printStackTrace();
          }
        }
        return com.starsector.prepatcher.agent.RepairFixture.apply(name, input);
      }
    }, true);
  }
  static void require(boolean valid) {
    if (!valid) throw new AssertionError();
  }
}
