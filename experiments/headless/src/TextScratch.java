import java.io.BufferedInputStream;
import java.io.InputStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.*;
import java.security.ProtectionDomain;

/** Reuse the RC10 text reader's 1 MiB scratch only for ordinary VFS streams.
 * The decoder, read sizes, loop, exception handling and close remain in RC10. */
public final class TextScratch implements ClassFileTransformer {
  private static final boolean CONTROL = Boolean.getBoolean("controlScratch");
  private static final ThreadLocal<byte[]> idle = new ThreadLocal<>();
  private static final ClassDesc HERE = ClassDesc.of("TextScratch");
  private static volatile boolean installed;
  private static volatile Throwable failure;

  public static void register(Instrumentation inst) {
    if (!CONTROL) inst.addTransformer(new TextScratch());
  }

  public static void report() {
    if ((!CONTROL && !installed) || failure != null)
      throw new IllegalStateException("Missing RC10 scratch adapter", failure);
    System.out.println("[Probe] text scratch control=" + CONTROL + " installed=" + installed);
  }

  public static byte[] borrow(int size, InputStream input) {
    if (input != null && input.getClass() == BufferedInputStream.class) {
      byte[] buffer = idle.get();
      if (buffer != null && buffer.length == size) {
        // A nested read on the same thread must have its own array.
        idle.set(null);
        return buffer;
      }
    }
    return new byte[size];
  }

  public static void release(byte[] buffer, InputStream input) {
    if (input != null && input.getClass() == BufferedInputStream.class) idle.set(buffer);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (CONTROL || !"com/fs/starfarer/loading/LoadingUtils".equals(name)) return null;
    try {
      var cf = ClassFile.of();
      var model = cf.parse(input);
      int[] counts = new int[2];
      byte[] updated = cf.transformClass(model,
          ClassTransform.transformingMethods(
              m -> m.methodName().equalsString("super")
                  && m.methodType().equalsString("(Ljava/io/InputStream;)Ljava/lang/String;"),
              MethodTransform.transformingCode(new CodeTransform() {
                boolean oneMiB;
                int slot = -1;
                @Override
                public void accept(CodeBuilder b, CodeElement e) {
                  if (e instanceof Instruction i) {
                    if (oneMiB && i instanceof NewPrimitiveArrayInstruction array
                        && array.typeKind() == TypeKind.BYTE) {
                      b.aload(0).invokestatic(HERE, "borrow",
                          MethodTypeDesc.ofDescriptor("(ILjava/io/InputStream;)[B"));
                      counts[0]++;
                      oneMiB = false;
                      return;
                    }
                    if (counts[0] == 1 && slot == -1) {
                      if (i instanceof StoreInstruction s && s.opcode() == Opcode.ASTORE_1) slot = s.slot();
                      else throw new IllegalStateException("Unexpected RC10 scratch local");
                    }
                    if (i.opcode() == Opcode.ARETURN) {
                      b.aload(slot).aload(0).invokestatic(HERE, "release",
                          MethodTypeDesc.ofDescriptor("([BLjava/io/InputStream;)V"));
                      counts[1]++;
                    }
                    oneMiB = i instanceof ConstantInstruction k && Integer.valueOf(1 << 20).equals(k.constantValue());
                  }
                  b.with(e);
                }
              })));
      if (counts[0] != 1 || counts[1] != 1) throw new IllegalStateException("Unexpected RC10 text reader");
      installed = true;
      return updated;
    } catch (Exception | LinkageError error) {
      failure = error;
      error.printStackTrace();
      return null;
    }
  }
}
