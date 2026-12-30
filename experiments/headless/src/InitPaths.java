import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;

/**
 * Linux RC10 arena only, registered in Backend.premain on stock RC10. Changes the diagnostic
 * path accumulator in two original methods. No helper calls from transformed code,
 * cache, static game references, change to resource resolution or to stream ownership.
 */
public final class InitPaths implements ClassFileTransformer {
  private static final String TARGET = "com/fs/util/C";
  // Local fs.common_obf.jar before any transformations.
  private static final String EXPECTED = "687c72164621c1dd3fb9cc981b695d0174bace9623c68b9f1b0b096e8094867f";
  private static final ClassDesc BUILDER = ClassDesc.of("java.lang.StringBuilder");
  private static final boolean CONTROL = Boolean.getBoolean("controlMounts");
  private static final ClassDesc LOG = CONTROL ? BUILDER : ClassDesc.of("java.util.StringJoiner");
  private static final ClassDesc SEQUENCE = ClassDesc.of("java.lang.CharSequence");

  public static void register(Instrumentation inst) {
    inst.addTransformer(new InitPaths());
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name) || cls != null) return null;
    try {
      String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!EXPECTED.equals(digest)) {
        System.err.println("[InitPaths] SKIP unexpected unmodified FileLoader sha256=" + digest);
        return null;
      }
      byte[] out = rewrite(input);
      System.err.println("[InitPaths] APPLIED FileLoader single+merged diagnostics control=" + CONTROL);
      return out;
    } catch (Exception | LinkageError e) {
      System.err.println("[InitPaths] SKIP " + e);
      return null;
    }
  }

  private static byte[] rewrite(byte[] input) {
    var cf = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS, ClassFile.ClassHierarchyResolverOption
        .of(ClassHierarchyResolver.ofResourceParsing(ClassLoader.getSystemClassLoader())));
    var model = cf.parse(input);
    int[] changed = {0};
    var bytes = cf.transformClass(model, (cb, element) -> {
      if (element instanceof MethodModel m) {
        boolean single = m.methodName().equalsString("Object")
            && m.methodType().equalsString("(Ljava/lang/String;Z)Ljava/io/InputStream;");
        boolean merged = m.methodName().equalsString("Ò00000")
            && m.methodType().equalsString("(Ljava/lang/String;)Ljava/util/List;");
        if (single || merged) {
          cb.transformMethod(m,
              MethodTransform.transformingCode(CodeTransform.ofStateful(() -> new Accumulator(single ? 4 : 3))));
          changed[0]++;
          return;
        }
      }
      cb.with(element);
    });
    if (changed[0] != 2) throw new IllegalStateException("FileLoader method count " + changed[0]);
    var errors = cf.verify(bytes);
    if (!errors.isEmpty()) throw new IllegalStateException(errors.getFirst());
    return bytes;
  }

  // Only the two exact methods in EXPECTED. The diagnostic slot starts as "".
  // Replace both "s = new StringBuilder(String.valueOf(s)).append(...).toString()"
  // sites with an accumulator. The joiner keeps references to the original strings
  // (including the original separators), copying their characters only on a miss.
  // Keep the original substring even for the empty path list.
  private static final class Accumulator implements CodeTransform {
    private final int slot;
    private int stores, loads, skip;
    Accumulator(int slot) {
      this.slot = slot;
    }

    @Override
    public void accept(CodeBuilder b, CodeElement e) {
      if (!(e instanceof Instruction)) {
        b.with(e);
        return;
      }
      if (skip > 0) {
        skip--;
        return;
      }
      if (stores == 0 && e instanceof ConstantInstruction k && "".equals(k.constantValue())) {
        b.new_(LOG).dup();
        if (CONTROL) b.invokespecial(LOG, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void));
        else b.ldc("").invokespecial(LOG, "<init>", MethodTypeDesc.of(ConstantDescs.CD_void, SEQUENCE));
        return;
      }
      if (stores >= 1 && stores <= 2) {
        if (e instanceof NewObjectInstruction n && n.className().asSymbol().equals(BUILDER)) {
          // NEW, DUP, ALOAD slot, String.valueOf, StringBuilder.<init>
          b.aload(slot);
          skip = 4;
          return;
        }
        if (e instanceof InvokeInstruction i && i.name().equalsString("toString")) return;
        if (!CONTROL && e instanceof InvokeInstruction i && i.name().equalsString("append")) {
          b.invokevirtual(LOG, "add", MethodTypeDesc.of(LOG, SEQUENCE));
          return;
        }
      }
      if (e instanceof StoreInstruction s && s.slot() == slot) stores++;
      if (e instanceof LoadInstruction l && l.slot() == slot && ++loads == 1) {
        b.aload(slot).invokevirtual(LOG, "toString", MethodTypeDesc.of(ConstantDescs.CD_String)).astore(slot);
      }
      b.with(e);
    }

    @Override
    public void atEnd(CodeBuilder b) {
      if (stores != 4 || loads != 3 || skip != 0) throw new IllegalStateException("unexpected accumulator");
    }
  }
}
