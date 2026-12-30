import com.starsector.prepatcher.headless.core.CpuTextureStore;
import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.ProtectionDomain;
import java.util.HexFormat;

import static java.lang.constant.ConstantDescs.CD_int;

/** RC10 adapter for the headless experiment. Register before Prepatcher. */
public final class CpuTexture implements ClassFileTransformer {
  static final String TARGET = "com/fs/graphics/TextureLoader";
  // Instruction offsets below are for this exact input only.
  private static final String SHA = "5ab39bddb75d327c352f9803bdc678f8fc544a28aba86c428402371030e213e2";
  private static final ClassDesc TEXTURE = ClassDesc.of("com.fs.graphics.Texture");
  private static final ClassDesc STORE = CpuTextureStore.class.describeConstable().orElseThrow();
  private static final ClassDesc ADAPTER = ClassDesc.of("CpuTexture");
  private static final boolean CAPTURE = Boolean.getBoolean("captureTextures");
  private static final ClassDesc EXPORT = ClassDesc.of("TextureCapture");
  private static volatile boolean installed;
  private static volatile Throwable failure;

  public static void register(Instrumentation instrumentation) {
    instrumentation.addTransformer(new CpuTexture());
  }

  public static void requireInstalled() {
    if (!installed || failure != null) {
      throw new IllegalStateException("RC10 CPU texture loader unavailable", failure);
    }
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    try {
      if (!TARGET.equals(name)) {
        byte[] hydro = CpuTextureHydro.apply(name, input);
        if (hydro != null) System.out.println("[Probe] CpuTextureHydro installed " + name);
        return hydro;
      }
      byte[] out = apply(input);
      installed = true;
      System.out.println("[Probe] CpuTexture installed");
      return out;
    } catch (Throwable t) {
      failure = t;
      t.printStackTrace();
      return null;
    }
  }

  public static void bind(int target, int id) {
    if (target != 3553) throw new UnsupportedOperationException("texture target " + target);
    CpuTextureStore.bind(id);
  }

  public static int dimension(int target, int level, int parameter) {
    if (target != 3553 || level != 0 || (parameter != 4096 && parameter != 4097)) {
      throw new UnsupportedOperationException("RC10 texture query " + target + "/" + level + "/" + parameter);
    }
    var image = CpuTextureStore.image(CpuTextureStore.bound());
    if (image == null) return 0;
    return parameter == 4096 ? image.width() : image.height();
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  static byte[] apply(byte[] input) {
    try {
      String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!SHA.equals(actual)) throw new IllegalArgumentException("Unexpected RC10 TextureLoader " + actual);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }

    ClassFile cf = ClassFile.of();
    byte[] out = cf.transformClass(cf.parse(input),
        edit("<init>", "()V", CpuTexture::constructor).andThen(edit("Ò00000", "()I", CpuTexture::allocate))
            .andThen(edit("o00000", "(Ljava/awt/image/BufferedImage;Lcom/fs/graphics/Texture;)Ljava/nio/ByteBuffer;",
                new Statistics()))
            .andThen(edit("o00000", "(Ljava/awt/image/BufferedImage;IIII)Lcom/fs/graphics/Texture;", CpuTexture::image))
            .andThen(edit("o00000", "(Lcom/fs/graphics/Texture;Ljava/lang/String;IIIIZ)Lcom/fs/graphics/Texture;",
                new FileRead())));
    var issues = cf.verify(out);
    if (!issues.isEmpty()) throw new IllegalStateException(issues.getFirst());
    return out;
  }

  private interface Edit {
    void emit(CodeBuilder c, int pc, Instruction i);
  }

  private static ClassTransform edit(String method, String desc, Edit edit) {
    return ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString(desc), new CodeTransform() {
          int offset;
          public void accept(CodeBuilder c, CodeElement e) {
            if (e instanceof Instruction i) {
              edit.emit(c, offset, i);
              offset += i.sizeInBytes();
            } else c.with(e);
          }
        });
  }

  private static void constructor(CodeBuilder c, int pc, Instruction i) {
    // The one-element direct buffer served only the old name allocator.
    if (pc < 15 || pc >= 23) c.with(i);
  }

  private static void allocate(CodeBuilder c, int pc, Instruction i) {
    if (pc == 0) c.invokestatic(STORE, "allocate", sig("()I")).ireturn();
  }

  private static final class Statistics implements Edit {
    private Label done;

    public void emit(CodeBuilder c, int pc, Instruction i) {
      // RC10 computes power-of-two dimensions, UV and white defaults
      // before this point. Let it finalize all three colors at 648.
      if (pc == 110) {
        if (CAPTURE) c.aload(1).aload(2).invokestatic(EXPORT, "pixels",
            sig("(Ljava/awt/image/BufferedImage;Lcom/fs/graphics/Texture;)V"));
        done = c.newLabel();
        Label perPixel = c.newLabel();
        c.aload(1).aload(12).aload(13).aload(14)
            .invokestatic(ClassDesc.of("CpuTexturePixels"), "rows", sig("(Ljava/awt/image/BufferedImage;[F[F[F)[F"))
            .astore(17).aload(17).ifnull(perPixel);
        for (int j = 0; j < 4; j++) c.aload(17).bipush((byte) j).faload().fstore(8 + j);
        c.goto_(done).labelBinding(perPixel);
      }
      if (pc == 648) c.labelBinding(done);
      // Keep getData()/getPixel() semantics on the generic path. Elide
      // both direct allocations and both pixel writes. Local 3 stays null.
      if ((pc >= 138 && pc < 164) || (pc >= 208 && pc < 276) || (pc >= 368 && pc < 441) || (pc >= 475 && pc < 529))
        return;
      c.with(i);
    }
  }

  private static void define(CodeBuilder c) {
    c.iconst_0().invokestatic(STORE, "define", sig("(IIIZ)V"));
  }

  private static void image(CodeBuilder c, int pc, Instruction i) {
    if (pc == 42) c.invokestatic(ADAPTER, "bind", sig("(II)V"));
    // Keep internal format and padded dimensions. Omit sampling parameters,
    // upload, byte accounting and disposal of the absent pixel buffer.
    else if (pc == 166) define(c);
    else if (pc < 122 || (pc >= 149 && pc < 166) || pc >= 231) c.with(i);
  }

  private static final class FileRead implements Edit {
    private Label start;

    public void emit(CodeBuilder c, int pc, Instruction i) {
      if (CpuTexturePixels.PREPARE) {
        var stats = ClassDesc.of("CpuTexturePixels");
        if (pc == 50) {
          start = c.newLabel();
          c.invokestatic(stats, "startFile", sig("()V")).labelBinding(start);
        }
        // A filter can mutate the same image in place or issue a nested texture load.
        if (pc == 82) c.invokestatic(stats, "discard", sig("()V"));
        if (pc == 144) {
          // A failed decode must close its claim before an unrelated L.Ò00000 read.
          // rows() consumes the pending result on every normal return from this region.
          var end = c.newLabel();
          var handler = c.newLabel();
          var resume = c.newLabel();
          c.labelBinding(end).goto_(resume).labelBinding(handler).invokestatic(stats, "discard", sig("()V")).athrow()
              .labelBinding(resume).exceptionCatchAll(start, end, handler);
        }
      }
      file(c, pc, i);
    }
  }

  private static void file(CodeBuilder c, int pc, Instruction i) {
    // The image local has already been reused for the mip decision by the time
    // storage is defined. Commit its earlier snapshot only at a successful return.
    if (CAPTURE && pc == 420) c.aload(1).invokestatic(EXPORT, "complete", sig("(Lcom/fs/graphics/Texture;)V"));
    if (pc == 39) {
      c.dup().invokevirtual(TEXTURE, "loadIfDeferred", sig("()V")).dup().getfield(TEXTURE, "target", CD_int).swap()
          .getfield(TEXTURE, "textureID", CD_int).invokestatic(ADAPTER, "bind", sig("(II)V"));
    } else if (pc == 336) define(c);
    // The mip decision at 170..219 can force full replacement. Subimage
    // updates preserve storage. Use dimensions from before the image filter.
    else if (pc < 220 || (pc >= 278 && pc < 283) || pc == 313 || (pc >= 318 && pc < 336) || pc >= 420) c.with(i);
  }
}
