import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.security.*;
import java.util.HexFormat;

/** One RC10 VFS transformation. Match single and merged reads once, keeping the filters,
 * diagnostics, per-mount checks and stream origin in the loader's own traversal. */
public final class InitPaths implements ClassFileTransformer {
  private static final String TARGET = "com/fs/util/C";
  // Local fs.common_obf.jar before any transformations.
  private static final String EXPECTED = "687c72164621c1dd3fb9cc981b695d0174bace9623c68b9f1b0b096e8094867f";
  private static final ClassDesc BUILDER = ClassDesc.of("java.lang.StringBuilder");
  private static final boolean CONTROL = Boolean.getBoolean("controlMounts");
  private static final ClassDesc LOG = CONTROL ? BUILDER : ClassDesc.of("java.util.StringJoiner");
  private static final ClassDesc SEQUENCE = ClassDesc.of("java.lang.CharSequence");

  private static volatile boolean installed;
  private static volatile Throwable failure;
  private final boolean scoped;

  private InitPaths(boolean scoped) {
    this.scoped = scoped;
  }

  public static void register(Instrumentation inst, boolean scoped) {
    inst.addTransformer(new InitPaths(scoped));
    if (scoped) inst.addTransformer(new ScopedLookup());
  }

  static void requireInstalled() {
    if (!installed || failure != null) throw new IllegalStateException("File mount adapter did not install", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (!TARGET.equals(name) || cls != null) return null;
    try {
      String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!EXPECTED.equals(digest)) throw new IllegalArgumentException("Unexpected RC10 FileLoader " + digest);
      byte[] out = rewrite(input);
      installed = true;
      System.err.println("[InitPaths] APPLIED FileLoader control=" + CONTROL + " scoped=" + scoped + " mountOwners="
          + MountIndex.PRUNE);
      return out;
    } catch (Exception | LinkageError e) {
      failure = e;
      System.err.println("[InitPaths] failed " + e);
      return null;
    }
  }

  private byte[] rewrite(byte[] input) {
    var cf = ClassFile.of(ClassFile.StackMapsOption.GENERATE_STACK_MAPS, ClassFile.ClassHierarchyResolverOption
        .of(ClassHierarchyResolver.ofResourceParsing(ClassLoader.getSystemClassLoader())));
    var model = cf.parse(input);
    int[] changed = {0}, count = {0, 0};
    var bytes = cf.transformClass(model, (cb, element) -> {
      if (element instanceof MethodModel m) {
        boolean single = m.methodName().equalsString("Object")
            && m.methodType().equalsString("(Ljava/lang/String;Z)Ljava/io/InputStream;");
        boolean merged = m.methodName().equalsString("Ò00000")
            && m.methodType().equalsString("(Ljava/lang/String;)Ljava/util/List;");
        if (single || merged) {
          cb.transformMethod(m, MethodTransform
              .transformingCode(CodeTransform.ofStateful(() -> new Accumulator(single ? 4 : 3, scoped && single))));
          changed[0]++;
          return;
        }
        var sig = m.methodType().stringValue();
        boolean listing = switch (m.methodName().stringValue() + sig) {
          case "o00000(Ljava/lang/String;Ljava/lang/String;)Ljava/util/List;",
              "o00000(Ljava/lang/String;Ljava/lang/String;Z)Ljava/util/List;",
              "Object(Ljava/lang/String;)Ljava/util/List;" ->
            true;
          default -> false;
        };
        if (listing) {
          cb.transformMethod(m, MethodTransform.transformingCode((b, item) -> {
            if (item instanceof InvokeInstruction call && call.owner().asInternalName().equals("java/io/File")
                && call.name().equalsString("<init>") && call.type().equalsString("(Ljava/lang/String;)V")) {
              b.invokestatic(ClassDesc.of("MountIndex"), "directory",
                  MethodTypeDesc.ofDescriptor("(Ljava/lang/String;)Ljava/lang/String;"));
              count[1]++;
            }
            b.with(item);
          }));
          return;
        }
        if (sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/InputStream;")
            || sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/File;")
            || sig.equals("(Ljava/lang/String;Lcom/fs/util/C$Oo;)J")) {
          boolean time = sig.endsWith(")J");
          cb.transformMethod(m, MethodTransform.transformingCode(new CodeTransform() {
            public void atStart(CodeBuilder b) {
              var present = b.newLabel();
              b.aload(2).getfield(ClassDesc.of("com.fs.util.C$Oo"), "Object", ConstantDescs.CD_String).aload(1).aload(2)
                  .getfield(ClassDesc.of("com.fs.util.C$Oo"), "o00000", ClassDesc.of("com.fs.util.C$o"))
                  .invokestatic(ClassDesc.of("MountIndex"), "lookup",
                      MethodTypeDesc
                          .ofDescriptor("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/Enum;)Ljava/lang/String;"))
                  .astore(1).aload(1).ifnonnull(present);
              if (time) b.lconst_0().lreturn();
              else b.aconst_null().areturn();
              b.labelBinding(present);
            }
            public void accept(CodeBuilder b, CodeElement s) {
              b.with(s);
            }
          }));
          count[0]++;
          return;
        }
      }
      cb.with(element);
    });
    if (changed[0] != 2) throw new IllegalStateException("FileLoader method count " + changed[0]);
    if (count[1] != 7) throw new IllegalStateException("File listing sites=" + count[1]);
    if (count[0] != 3) throw new IllegalStateException("File lookup methods=" + count[0]);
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
    private final boolean scoped;
    private int stores, loads, skip, probes, opens;
    Accumulator(int slot, boolean scoped) {
      this.scoped = scoped;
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
      if (scoped && e instanceof FieldInstruction f && f.opcode() == Opcode.GETFIELD
          && f.owner().asInternalName().equals(TARGET) && f.name().equalsString("Ò00000")
          && f.type().equalsString("Ljava/util/List;")) {
        // Both one-shot filters have already been consumed. Keep the actual list on the stack.
        b.with(f).dup().aload(1).aload(3).iload(2).invokestatic(ClassDesc.of("ScopedLookup"), "probe",
            MethodTypeDesc.ofDescriptor("(Ljava/util/List;Ljava/lang/String;Ljava/lang/String;Z)V"));
        probes++;
        return;
      }
      if (e instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKEVIRTUAL
          && call.owner().asInternalName().equals(TARGET) && call.name().equalsString("Ô00000")
          && call.type().equalsString("(Ljava/lang/String;Lcom/fs/util/C$Oo;)Ljava/io/InputStream;")) {
        opens++;
        if (MountIndex.PRUNE) {
          b.invokestatic(ClassDesc.of("MountIndex"), "open",
              call.typeSymbol().insertParameterTypes(0, call.owner().asSymbol()));
          return;
        }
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
      if (probes != (scoped ? 1 : 0) || opens != 1) throw new IllegalStateException("unexpected RC10 root search");
      if (stores != 4 || loads != 3 || skip != 0) throw new IllegalStateException("unexpected accumulator");
    }
  }
}
