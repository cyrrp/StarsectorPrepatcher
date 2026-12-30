package com.starsector.prepatcher.headless.core;

import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.*;
import java.security.*;
import java.util.HexFormat;
import javax.imageio.ImageIO;

/**
 * RC10 startup image adapter. Keep the original L.String open for every request.
 * Only its ImageIO.read can reuse a byte-identical result from the optional startup queue.
 * Audio prefetch, public loaders, sprite fields and file provenance are retained.
 */
public final class DirectImages {
  private DirectImages() {}

  private static final ClassDesc HERE = DirectImages.class.describeConstable().orElseThrow();
  private static final ThreadLocal<ImageDecodeQueue> local = new ThreadLocal<>();
  public static final String TARGET = "com/fs/graphics/L";
  private static final String SHA = "088419549c310f6ecb2aaa10391aad21cb48c83ea71b0b267a060f49cfd3c066";
  private static final String READ = "(Ljava/lang/String;)Ljava/awt/image/BufferedImage;";

  /** Install with CpuTextureLoader.apply(input, true). Call stop() in the owner's
   * finally block in case RC10 leaves its loading loop through an exception. */
  public static byte[] apply(byte[] input, int workers) {
    if (workers < 0 || workers > 3) throw new IllegalArgumentException("Expected 0..3 image workers");
    return transform(input, workers, HERE);
  }

  /** For a host that supplies its own queue, start, issued and stop callbacks. */
  public static byte[] apply(byte[] input, ClassDesc callbacks) {
    return transform(input, 0, callbacks);
  }

  private static void require(byte[] input) {
    try {
      var sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!SHA.equals(sha)) throw new IllegalArgumentException("Unrecognised L " + sha);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  // With the original RC10 queue, L.String opens and decodes on L$2 before the consumer asks.
  static byte[] observe(byte[] input, ClassDesc files) {
    require(input);
    var cf = ClassFile.of();
    var decoded = MethodTypeDesc.ofDescriptor("(Ljava/awt/image/BufferedImage;)V");
    return cf.transformClass(cf.parse(input), ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("String") && m.methodType().equalsString(READ), (b, e) -> {
          if (e instanceof InvokeInstruction i && i.name().equalsString("Ô00000"))
            b.invokestatic(files, "begin", MethodTypeDesc.of(ConstantDescs.CD_void));
          if (e instanceof Instruction i && i.opcode() == Opcode.ARETURN)
            b.dup().invokestatic(files, "decoded", decoded);
          b.with(e);
        }));
  }

  private static byte[] transform(byte[] input, int workers, ClassDesc images) {
    require(input);
    var cf = ClassFile.of();
    var model = cf.parse(input);
    boolean builtIn = images.equals(HERE);
    var owner = ClassDesc.ofInternalName(TARGET);
    var read = MethodTypeDesc.ofDescriptor(READ);
    int[] changed = {0}, reads = {0};
    var bytes = cf.transformClass(model, (c, e) -> {
      if (e instanceof MethodModel m) {
        var type = m.methodTypeSymbol();
        switch (m.methodName().stringValue() + m.methodType().stringValue()) {
          case "Ó00000(Ljava/lang/String;)V" -> c.withMethodBody("Ó00000", type, m.flags().flagsMask(), b -> {
            b.aload(0);
            if (builtIn) b.loadConstant(workers);
            b.invokestatic(images, "queue", !builtIn ? type : type.insertParameterTypes(1, ConstantDescs.CD_int))
                .return_();
          });
          case "Ó00000()V" -> c.withMethodBody("Ó00000", type, m.flags().flagsMask(), b -> {
            // Keep the RC10 sound worker, with no idle L$2 image polling thread.
            b.iconst_1().iconst_0().invokestatic(owner, "super", MethodTypeDesc.ofDescriptor("(ZI)V"));
            if (builtIn) b.loadConstant(workers);
            b.invokestatic(images, "start", !builtIn ? type : type.insertParameterTypes(0, ConstantDescs.CD_int))
                .return_();
          });
          case "Ò00000" + READ -> c.withMethodBody("Ò00000", type, m.flags().flagsMask(), b -> {
            b.aload(0).invokestatic(owner, "String", read).aload(0).invokestatic(images, "issued",
                MethodTypeDesc.of(read.returnType(), read.returnType(), ConstantDescs.CD_String)).areturn();
          });
          case "String" + READ -> c.transformMethod(m, MethodTransform.transformingCode((b, part) -> {
            if (part instanceof InvokeInstruction i && i.opcode() == Opcode.INVOKESTATIC
                && i.owner().asInternalName().equals("javax/imageio/ImageIO") && i.name().equalsString("read")
                && i.type().equalsString("(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;")) {
              reads[0]++;
              b.aload(0).invokestatic(HERE, "read", i.typeSymbol().insertParameterTypes(1, ConstantDescs.CD_String));
            } else b.with(part);
          }));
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
    if (changed[0] != 5 || reads[0] != 1) throw new IllegalStateException("Missing image access");
    var issues = cf.verify(bytes);
    if (!issues.isEmpty()) throw new IllegalStateException(issues.getFirst());
    return bytes;
  }

  private static ImageDecodeQueue batch(int workers, boolean prepare) {
    var queue = local.get();
    if (queue == null) {
      queue = new ImageDecodeQueue(workers, DirectImages::preview, prepare ? RasterStatistics.Claim::offer : null,
          TextureCatalog.recordingCheck());
      local.set(queue);
    }
    return queue;
  }

  public static void queue(String name, int workers) {
    queue(name, workers, true);
  }

  public static void queue(String name, int workers, boolean prepare) {
    if (name != null && workers != 0 && !TextureCatalog.singleRead()) batch(workers, prepare).enqueue(name);
  }

  public static void start(int workers) {
    start(workers, true);
  }

  public static void start(int workers, boolean prepare) {
    TextureCatalog.batch(true);
    if (workers != 0 && !TextureCatalog.singleRead()) batch(workers, prepare).start();
  }

  // Only the single-root overload leaves RC10's one-shot suffix and mod filters untouched.
  // This predicts bytes, never the provider. The real open still runs in L.String.
  private static InputStream preview(String name) throws IOException {
    var files = com.fs.util.C.Object();
    synchronized (files) {
      for (var root : files.Ô00000()) {
        var in = files.Ô00000(name, root);
        if (in != null) return in;
      }
    }
    return null;
  }

  public static BufferedImage read(InputStream in, String name) throws IOException {
    var queue = local.get();
    return queue == null ? ImageIO.read(in) : queue.read(in, name);
  }

  // Private TextureLoader file requests only. Mirror L.String and its null-image retry.
  public static BufferedImage texture(String name, TextureCatalog.Request request) throws IOException {
    BufferedImage image;
    try (var in = new BufferedInputStream(com.fs.util.C.Object().Ô00000(name))) {
      image = request.read(in, name, local.get());
    }
    if (request.hit()) return null;
    issued(image, name);
    request.decoded(image, name);
    if (image != null) return image;
    try (var retry = new BufferedInputStream(com.fs.util.C.Object().Ô00000(name))) {
      return ImageIO.read(retry);
    }
  }

  public static BufferedImage issued(BufferedImage image, String name) {
    var queue = local.get();
    if (queue != null) queue.issued();
    return image;
  }

  public static void stop() {
    finish();
  }

  public static ImageDecodeQueue.Stats finish() {
    TextureCatalog.batch(false);
    RasterStatistics.Claim.discard();
    var queue = local.get();
    if (queue == null) return null;
    local.remove();
    queue.close();
    return queue.stats();
  }
}
