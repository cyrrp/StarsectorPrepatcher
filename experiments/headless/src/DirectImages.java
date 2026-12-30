import java.lang.classfile.*;
import java.lang.constant.*;
import java.security.*;
import java.util.HexFormat;

/**
 * Linux RC10 private startup profile. Keep the original L.String decoder
 * for synchronous reads and all misses in the optional startup queue.
 * Audio prefetch, public loaders, sprite fields and file provenance are retained.
 */
public final class DirectImages {
  static boolean installed;
  static final String TARGET = "com/fs/graphics/L";
  static final String SHA = "088419549c310f6ecb2aaa10391aad21cb48c83ea71b0b267a060f49cfd3c066";
  static final String READ = "(Ljava/lang/String;)Ljava/awt/image/BufferedImage;";
  static byte[] apply(byte[] input) {
    try {
      var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!SHA.equals(sha)) throw new IllegalArgumentException("Unrecognised L " + sha);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    var cf = ClassFile.of();
    var model = cf.parse(input);
    var images = ClassDesc.of("ImagePrefetch");
    var owner = ClassDesc.ofInternalName(TARGET);
    var read = MethodTypeDesc.ofDescriptor(READ);
    int[] changed = {0};
    var bytes = cf.transformClass(model, (c, e) -> {
      if (e instanceof MethodModel m) {
        var type = m.methodTypeSymbol();
        switch (m.methodName().stringValue() + m.methodType().stringValue()) {
          case "Ó00000(Ljava/lang/String;)V" -> c.withMethodBody("Ó00000", type, m.flags().flagsMask(),
              b -> b.aload(0).invokestatic(images, "queue", type).return_());
          case "Ó00000()V" -> c.withMethodBody("Ó00000", type, m.flags().flagsMask(), b ->
            // Keep the RC10 sound worker, with no idle L$2 image polling thread.
            b.iconst_1().iconst_0().invokestatic(owner, "super", MethodTypeDesc.ofDescriptor("(ZI)V"))
                .invokestatic(images, "start", type).return_());
          case "Ò00000" + READ -> c.withMethodBody("Ò00000", type, m.flags().flagsMask(), b -> {
            var ready = b.newLabel();
            b.aload(0).invokestatic(images, "take", read).dup().ifnonnull(ready).pop().aload(0)
                .invokestatic(owner, "String", read).labelBinding(ready).aload(0).invokestatic(images, "issued",
                    MethodTypeDesc.of(read.returnType(), read.returnType(), ConstantDescs.CD_String))
                .areturn();
          });
          case "Ò00000()V" -> c.transformMethod(m, MethodTransform.transformingCode((b, part) -> {
            if (part instanceof Instruction op && op.opcode() == Opcode.RETURN) b.invokestatic(images, "stop", type);
            b.with(part);
          }));
          default -> {
            c.with(e);
            return;
          }
        }
        changed[0]++;
        return;
      }
      c.with(e);
    });
    if (changed[0] != 4) throw new IllegalStateException("Missing image access");
    var issues = cf.verify(bytes);
    if (!issues.isEmpty()) throw new IllegalStateException(issues.getFirst());
    System.out.println("[Probe] L direct image read with optional CPU prefetch");
    installed = true;
    return bytes;
  }
}
