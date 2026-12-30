import java.lang.classfile.*;
import java.lang.constant.*;
import java.lang.reflect.AccessFlag;
import java.util.*;
import static java.lang.classfile.ClassFile.*;

/** Preserve the local LWJGL interface for the in-game Janino compiler. No native implementations are copied. */
final class StubSymbols {
  static byte[] supplement(String name, byte[] nativeBytes, byte[] stubBytes) {
    ClassFile cf = ClassFile.of();
    ClassModel origin = cf.parse(nativeBytes), stub = cf.parse(stubBytes);
    var fields = new HashSet<String>();
    var methods = new HashSet<String>();
    for (var f : stub.fields()) fields.add(f.fieldName().stringValue());
    for (var m : stub.methods()) methods.add(m.methodName().stringValue() + m.methodType().stringValue());
    return cf.transformClass(stub, new ClassTransform() {
      public void accept(ClassBuilder b, ClassElement e) {
        b.with(e);
      }
      @Override
      public void atEnd(ClassBuilder b) {
        for (var f : origin.fields()) {
          if (!f.flags().has(AccessFlag.PUBLIC) || !fields.add(f.fieldName().stringValue())) continue;
          if (f.flags().has(AccessFlag.STATIC) && f.findAttribute(Attributes.constantValue()).isPresent()) b.with(f);
          else if (name.endsWith("/ContextCapabilities") && f.fieldType().equalsString("Z")
              && !f.flags().has(AccessFlag.STATIC))
            b.withField(f.fieldName(), f.fieldType(), ACC_PUBLIC | ACC_FINAL);
        }
        ClassDesc ex = ClassDesc.of("java.lang.UnsupportedOperationException");
        for (var m : origin.methods()) {
          if (!m.flags().has(AccessFlag.PUBLIC) || !m.flags().has(AccessFlag.STATIC)) continue;
          String sig = m.methodName().stringValue() + m.methodType().stringValue();
          if (methods.add(sig)) b.withMethodBody(m.methodName(), m.methodType(), ACC_PUBLIC | ACC_STATIC, c -> c
              .ldc(name.substring(name.lastIndexOf('/') + 1) + "." + sig)
              .invokestatic(ClassDesc.of("probe.Counts"), "hit", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V"))
              .new_(ex).dup().ldc(name + "." + sig)
              .invokespecial(ex, "<init>", MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)V")).athrow());
        }
      }
    });
  }
}
