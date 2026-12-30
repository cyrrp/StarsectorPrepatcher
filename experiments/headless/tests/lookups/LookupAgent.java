import com.starsector.prepatcher.headless.core.RelationKeys;
import com.starsector.prepatcher.headless.core.EnabledModIndex;
import com.starsector.prepatcher.headless.core.SpecSource;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.instrument.*;
import java.security.ProtectionDomain;

public final class LookupAgent {
  public static void premain(String args, Instrumentation inst) {
    inst.addTransformer(new ClassFileTransformer() {
      @Override
      public byte[] transform(ClassLoader loader, String name, Class<?> prior, ProtectionDomain domain, byte[] input) {
        if (SpecSource.TARGET.equals(name))
          return com.starsector.prepatcher.agent.RepairFixture.apply(name, SpecSource.apply(input));
        if (RelationKeys.TARGET.equals(name)) return RelationKeys.apply(input);
        if (!EnabledModIndex.TARGET.equals(name)) return null;
        // Keep both real lookup methods. Omit only the constructor's filesystem scan.
        var cf = ClassFile.of();
        var fixture = cf.transformClass(cf.parse(input),
            ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("<init>"), (b, e) -> {
              if (e instanceof InvokeInstruction i && i.name().equalsString("updateList")) b.pop();
              else b.with(e);
            }));
        return EnabledModIndex.apply(fixture);
      }
    });
  }
}
