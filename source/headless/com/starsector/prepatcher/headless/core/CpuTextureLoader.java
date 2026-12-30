package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.lang.constant.ConstantDescs.CD_int;

/** RC10 TextureLoader with logical storage. Preserve the game's decoding, filtering and color finalization. */
public final class CpuTextureLoader {
  public static final String TARGET = "com/fs/graphics/TextureLoader";
  // Instruction offsets below are for this exact input only.
  private static final String SHA = "5ab39bddb75d327c352f9803bdc678f8fc544a28aba86c428402371030e213e2";
  private static final ClassDesc TEXTURE = ClassDesc.of("com.fs.graphics.Texture");
  private static final ClassDesc STORE = CpuTextureStore.class.describeConstable().orElseThrow();
  private final ClassDesc statistics;
  private final boolean prepare;
  private final ClassDesc capture;

  private CpuTextureLoader(ClassDesc statistics, boolean prepare, ClassDesc capture) {
    this.statistics = statistics;
    this.prepare = prepare;
    this.capture = files == null ? capture : null;
  }

  // The host chooses once, before the loader is defined. No recording class is
  // resolved or referenced by the transformed loader when capture is off.
  private static ClassDesc selected;
  private static boolean bound;
  private static ClassDesc files;

  static synchronized void select(ClassDesc owner) {
    if (bound || selected != null)
      throw new IllegalStateException("Select textures once, before defining the RC10 TextureLoader");
    selected = owner;
  }

  static synchronized void selectFiles(ClassDesc owner) {
    select(owner);
    files = owner;
  }

  static synchronized ClassDesc files() {
    return files;
  }

  static synchronized boolean capturing() {
    return bound && selected != null;
  }

  /** Transform the original RC10 bytes before defining TARGET. No worker hooks. */
  public static byte[] apply(byte[] input) {
    return apply(input, false);
  }

  /** Enable worker results only in conjunction with DirectImages. */
  public static byte[] apply(byte[] input, boolean workers) {
    var owner = workers ? RasterStatistics.Claim.class : RasterStatistics.class;
    return apply(input, owner.describeConstable().orElseThrow(), workers, null);
  }

  /** Bind static rows() and optional startFile()/discard() on the same statistics owner.
   * A non-null capture owner receives pixels() after filtering and complete() after a successful file load. */
  public static byte[] apply(byte[] input, ClassDesc statistics, boolean prepare, ClassDesc capture) {
    synchronized (CpuTextureLoader.class) {
      if (capture != null && selected != null && !capture.equals(selected))
        throw new IllegalStateException("Conflicting texture capture owners");
      if (capture == null) capture = selected;
      bound = true;
    }
    return new CpuTextureLoader(statistics, prepare, capture).transform(input);
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  private byte[] transform(byte[] input) {
    try {
      String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!SHA.equals(actual)) throw new IllegalArgumentException("Unexpected RC10 TextureLoader " + actual);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }

    ClassFile cf = ClassFile.of();
    byte[] out = cf.transformClass(cf.parse(input),
        edit("<init>", "()V", CpuTextureLoader::constructor).andThen(edit("Ò00000", "()I", CpuTextureLoader::allocate))
            .andThen(edit("o00000", "(Ljava/awt/image/BufferedImage;Lcom/fs/graphics/Texture;)Ljava/nio/ByteBuffer;",
                new Statistics()))
            .andThen(edit("o00000", "(Ljava/awt/image/BufferedImage;IIII)Lcom/fs/graphics/Texture;", CpuTextureLoader::image))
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

  private final class Statistics implements Edit {
    private Label done;

    public void emit(CodeBuilder c, int pc, Instruction i) {
      // RC10 computes power-of-two dimensions, UV and white defaults
      // before this point. Let it finalize all three colors at 648.
      if (pc == 110) {
        if (capture != null) c.aload(1).aload(2).invokestatic(capture, "pixels",
            sig("(Ljava/awt/image/BufferedImage;Lcom/fs/graphics/Texture;)V"));
        done = c.newLabel();
        Label perPixel = c.newLabel();
        c.aload(1).aload(12).aload(13).aload(14)
            .invokestatic(statistics, "rows", sig("(Ljava/awt/image/BufferedImage;[F[F[F)[F"))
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
    if (pc == 42) c.invokestatic(STORE, "bind", sig("(II)V"));
    // Keep internal format and padded dimensions. Omit sampling parameters,
    // upload, byte accounting and disposal of the absent pixel buffer.
    else if (pc == 166) define(c);
    else if (pc < 122 || (pc >= 149 && pc < 166) || pc >= 231) c.with(i);
  }

  private final class FileRead implements Edit {
    private Label start;
    private int source;

    public void emit(CodeBuilder c, int pc, Instruction i) {
      if (files != null) {
        if (pc == 0) {
          source = c.allocateLocal(TypeKind.REFERENCE);
          c.aconst_null().astore(source);
        }
        if (pc == 50) c.invokestatic(files, "begin", sig("()V"));
        if (pc == 57) c.aload(10).invokestatic(files, "end",
            sig("(Ljava/awt/image/BufferedImage;)Ljava/io/File;")).astore(source);
        if (pc == 82) c.aconst_null().astore(source); // A filter can change pixels or trigger nested reads.
        if (pc == 420) c.aload(1).aload(source).invokestatic(files, "complete",
            sig("(Lcom/fs/graphics/Texture;Ljava/io/File;)V"));
      }
      if (prepare) {
        if (pc == 50) {
          start = c.newLabel();
          c.invokestatic(statistics, "startFile", sig("()V")).labelBinding(start);
        }
        // A filter can mutate the same image in place or issue a nested texture load.
        if (pc == 82) c.invokestatic(statistics, "discard", sig("()V"));
        if (pc == 144) {
          // A failed decode must close its claim before an unrelated L.Ò00000 read.
          // rows() consumes the pending result on every normal return from this region.
          var end = c.newLabel();
          var handler = c.newLabel();
          var resume = c.newLabel();
          c.labelBinding(end).goto_(resume).labelBinding(handler).invokestatic(statistics, "discard", sig("()V")).athrow()
              .labelBinding(resume).exceptionCatchAll(start, end, handler);
        }
      }
      file(c, pc, i);
    }
  }

  private void file(CodeBuilder c, int pc, Instruction i) {
    // The image local has already been reused for the mip decision by the time
    // storage is defined. Commit its earlier snapshot only at a successful return.
    if (capture != null && pc == 420) c.aload(1).invokestatic(capture, "complete", sig("(Lcom/fs/graphics/Texture;)V"));
    if (pc == 39) {
      c.dup().invokevirtual(TEXTURE, "loadIfDeferred", sig("()V")).dup().getfield(TEXTURE, "target", CD_int).swap()
          .getfield(TEXTURE, "textureID", CD_int).invokestatic(STORE, "bind", sig("(II)V"));
    } else if (pc == 336) define(c);
    // The mip decision at 170..219 can force full replacement. Subimage
    // updates preserve storage. Use dimensions from before the image filter.
    else if (pc < 220 || (pc >= 278 && pc < 283) || pc == 313 || (pc >= 318 && pc < 336) || pc >= 420) c.with(i);
  }
}
