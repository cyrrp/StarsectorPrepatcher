package com.starsector.prepatcher.headless.core;

import java.lang.classfile.*;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;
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
  private static final String READ = "(Lcom/fs/graphics/Texture;Ljava/lang/String;IIIIZ)Lcom/fs/graphics/Texture;";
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
  private static boolean bound, catalogSelected;

  static synchronized void selectCatalog() {
    if (bound || selected != null || catalogSelected)
      throw new IllegalStateException("Select a single texture source before loading RC10");
    catalogSelected = true;
  }
  private static ClassDesc files;

  static synchronized void select(ClassDesc owner) {
    if (bound || selected != null || catalogSelected)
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
      if (catalogSelected && capture != null) throw new IllegalStateException("Texture catalogs exclude capture");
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
    var model = cf.parse(input);
    int mipmaps = files == null ? -1 : mipmapsSlot(model);
    byte[] out = cf.transformClass(model, edit("<init>", "()V", CpuTextureLoader::constructor)
        .andThen(edit("Ò00000", "()I", CpuTextureLoader::allocate))
        .andThen(edit("o00000", "(Ljava/awt/image/BufferedImage;Lcom/fs/graphics/Texture;)Ljava/nio/ByteBuffer;",
            new Statistics()))
        .andThen(
            edit("o00000", "(Ljava/awt/image/BufferedImage;IIII)Lcom/fs/graphics/Texture;", CpuTextureLoader::image))
        .andThen(edit("o00000", READ, new FileRead(mipmaps))));
    var issues = cf.verify(out);
    if (!issues.isEmpty()) throw new IllegalStateException(issues.getFirst());
    return out;
  }

  // Read the decision used by RC10's GL_TEXTURE_MIN_FILTER branch, including its force-mipmap list.
  private static int mipmapsSlot(ClassModel model) {
    var method = model.methods().stream().filter(m -> m.methodName().equalsString("o00000")
        && m.methodType().equalsString(READ)).findFirst().orElseThrow();
    var ops = method.code().orElseThrow().elementStream().filter(Instruction.class::isInstance)
        .map(Instruction.class::cast).toList();
    for (int i = 7; i < ops.size(); ++i)
      if (ops.get(i) instanceof InvokeInstruction call && call.opcode() == Opcode.INVOKESTATIC
          && call.owner().asInternalName().equals("org/lwjgl/opengl/GL11") && call.name().equalsString("glTexParameteri")
          && call.type().equalsString("(III)V") && ops.get(i - 1) instanceof ConstantInstruction filter
          && filter.constantValue().equals(9987) && ops.get(i - 2) instanceof ConstantInstruction param
          && param.constantValue().equals(10241) && ops.get(i - 3).opcode() == Opcode.ILOAD_3
          && ops.get(i - 4).opcode() == Opcode.ISTORE && ops.get(i - 5).opcode() == Opcode.ICONST_0
          && ops.get(i - 6).opcode() == Opcode.IFEQ && ops.get(i - 7) instanceof LoadInstruction load
          && load.typeKind() == TypeKind.INT) return load.slot();
    throw new IllegalStateException("Missing RC10 mipmap decision");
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
            .invokestatic(statistics, "rows", sig("(Ljava/awt/image/BufferedImage;[F[F[F)[F")).astore(17).aload(17)
            .ifnull(perPixel);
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
    private final int mipmaps;
    private Label start;
    private int source, image, request;
    private Label decoded, ready;
    private final ClassDesc catalog = TextureCatalog.class.describeConstable().orElseThrow();
    private final ClassDesc meta = catalog.nested("Request");
    private final ClassDesc loader = ClassDesc.ofInternalName(TARGET);
    private final ClassDesc color = ClassDesc.of("java.awt.Color");

    FileRead(int mipmaps) { this.mipmaps = mipmaps; }

    private void metadata(CodeBuilder c, int pc) {
      if (pc == 0) {
        request = c.allocateLocal(TypeKind.REFERENCE);
        c.aconst_null().astore(request);
      }
      if (pc == 50) {
        var original = c.newLabel();
        decoded = c.newLabel();
        ready = c.newLabel();
        c.aload(0).getfield(loader, "new", ClassDesc.of("com.fs.graphics.I")).ifnonnull(original)
            .invokestatic(catalog, "request", MethodTypeDesc.of(meta)).astore(request).aload(request).ifnull(original);
        c.aload(2).aload(request)
            .invokestatic(ClassDesc.of(CpuTextureLoader.class.getPackageName(), "DirectImages"), "texture",
                MethodTypeDesc.of(ClassDesc.of("java.awt.image.BufferedImage"), ClassDesc.of("java.lang.String"), meta))
            .astore(10).aload(request).invokevirtual(meta, "hit", sig("()Z")).ifeq(decoded);
        if (prepare) c.invokestatic(statistics, "discard", sig("()V"));
        for (String field : new String[]{"width", "height"}) {
          boolean width = field.equals("width");
          c.aload(0).aload(request).invokevirtual(meta, field, sig("()I")).putfield(loader, width ? "o00000" : "while",
              CD_int);
          c.aload(1).aload(request).invokevirtual(meta, field, sig("()I")).invokevirtual(TEXTURE,
              width ? "setWidth" : "setHeight", sig("(I)V"));
        }
        for (String field : new String[]{"height", "width"})
          c.aload(1).aload(request).invokevirtual(meta, field, sig("()I")).invokestatic(catalog, "padded", sig("(I)I"))
              .invokevirtual(TEXTURE, field.equals("width") ? "setTextureWidth" : "setTextureHeight", sig("(I)V"));
        c.aload(request).invokevirtual(meta, "format", sig("()I")).istore(8);
        c.aload(0).aload(request).invokevirtual(meta, "average", MethodTypeDesc.of(color))
            .putfield(loader, "õ00000", color).aload(0).aload(request)
            .invokevirtual(meta, "bright", MethodTypeDesc.of(color)).putfield(loader, "interface", color).aload(0)
            .aload(request).invokevirtual(meta, "median", MethodTypeDesc.of(color)).putfield(loader, "Ó00000", color)
            .goto_(ready).labelBinding(original);
      }
      if (pc == 57) c.labelBinding(decoded);
      if (pc == 82) c.aconst_null().astore(request);
      if (pc == 146) c.labelBinding(ready);
      if (pc == 420) {
        var done = c.newLabel();
        c.aload(request).ifnull(done).aload(request).aload(0).getfield(loader, "o00000", CD_int).aload(0)
            .getfield(loader, "while", CD_int).iload(8).aload(0).getfield(loader, "õ00000", color).aload(0)
            .getfield(loader, "interface", color).aload(0).getfield(loader, "Ó00000", color)
            .invokevirtual(meta, "complete", sig("(IIILjava/awt/Color;Ljava/awt/Color;Ljava/awt/Color;)V"))
            .labelBinding(done);
      }
    }

    public void emit(CodeBuilder c, int pc, Instruction i) {
      if (files != null) {
        if (pc == 0) {
          source = c.allocateLocal(TypeKind.REFERENCE);
          image = c.allocateLocal(TypeKind.REFERENCE);
          c.aconst_null().astore(source).aconst_null().astore(image);
        }
        if (pc == 50) c.invokestatic(files, "begin", sig("()V"));
        if (pc == 57)
          c.aload(10).invokestatic(files, "end", sig("(Ljava/awt/image/BufferedImage;)Ljava/io/File;")).astore(source);
        if (pc == 82) c.aconst_null().astore(source); // A filter can change pixels or trigger nested reads.
        if (pc == 137) c.aload(10).astore(image);
        if (pc == 420)
          c.aload(1).aload(source).aload(image).iload(mipmaps).invokestatic(files, "complete",
              sig("(Lcom/fs/graphics/Texture;Ljava/io/File;Ljava/awt/image/BufferedImage;Z)V"));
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
          c.labelBinding(end).goto_(resume).labelBinding(handler).invokestatic(statistics, "discard", sig("()V"))
              .athrow().labelBinding(resume).exceptionCatchAll(start, end, handler);
        }
      }
      if (catalogSelected) metadata(c, pc);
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
