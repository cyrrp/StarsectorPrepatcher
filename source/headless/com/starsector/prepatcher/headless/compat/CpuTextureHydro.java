package com.starsector.prepatcher.headless.compat;

import com.starsector.prepatcher.headless.core.CpuTextureStore;
import com.starsector.prepatcher.headless.core.ShipMaterials;
import java.awt.image.BufferedImage;
import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LocalVariable;
import java.lang.classfile.instruction.LocalVariableType;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.BufferOverflowException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;

/** Hydrofoil 1.24. Keep sprite selection, VFS reads, identifiers and level-zero replacements. */
public final class CpuTextureHydro {
  private CpuTextureHydro() {}

  public static final String LOGIC = "data/scripts/combat/hydrofoil/CombatLogicScript";
  public static final String SETTINGS = "data/scripts/combat/hydrofoil/SettingsLoader";
  public static final String ATLAS = "data/scripts/combat/hydrofoil/rendering/TextureAtlas";
  public static final String CORVUS = "data/scripts/combat/hydrofoil/compat/Corvus";
  public static final String DISTANT = "data/scripts/combat/hydrofoil/rendering/distant/RenderableDistantObject";
  private static final String IMAGE = "Ljava/awt/image/BufferedImage;";
  private static final Map<String, String> HASH =
      Map.of(ATLAS, "d8c9badf481594fe6fe8372caff8962397721fbd577819d16eaa8c2ecef2952b", CORVUS,
          "2ee8bc47da9d672efc44a90c6922f1835cc9e9905c7d173f7fca11be94e254a5", DISTANT,
          "a56f89f24d720858b58e75786be6a5390723abd3337ad323aec86122dcb26419", LOGIC,
          "efae522a09b9c6def22ece2cf8a7fbe8ef26a280e5b2551d73782d47e38d07e0", SETTINGS,
          "554f6fffd387a846e34ec6d482f6635338e5bda82f953bc85d782a562f4d9044");
  private static final ClassDesc STORE = CpuTextureStore.class.describeConstable().orElseThrow();
  private static final ClassDesc HERE = CpuTextureHydro.class.describeConstable().orElseThrow();

  public static void checkSize(int width, int height) {
    if (width <= 0 || height <= 0) throw new IllegalArgumentException("Invalid image " + width + "x" + height);
  }

  public static void checkLayer(BufferedImage image, float[] color) {
    if (image != null && color != null) java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, color[3]);
  }

  // Rollback packs the original image inside a buffer sized from the current storage.
  // Keep the failure before rebinding when an override does not fit.
  public static void checkCapacity(int width, int height, BufferedImage original) {
    int bytes = width * height * 4;
    if (bytes < 0) throw new IllegalArgumentException("Negative capacity " + bytes);
    if ((long) original.getWidth() * original.getHeight() * 4 > bytes) throw new BufferOverflowException();
  }

  static byte[] apply(String name, byte[] input) {
    if (name == null || !HASH.containsKey(name)) return null;
    try {
      var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
      if (!hash.equals(HASH.get(name))) throw new IllegalArgumentException("Unexpected " + name + " " + hash);
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    ClassFile cf = ClassFile.of();
    var model = cf.parse(input);
    ClassTransform plan = switch (name) {
      case LOGIC ->
        edit("buildAsteroidSwapMap", "(Ljava/util/HashMap;)V").andThen(edit("unbuildAsteroidSwapMap", "()V"));
      case SETTINGS ->
        edit("getSprite", "(Ljava/lang/String;Ljava/lang/String;ZZIZ)Lcom/fs/starfarer/api/graphics/SpriteAPI;")
            .andThen(edit("getTexture", "(Ljava/lang/String;Ljava/lang/String;ZZII)I")).andThen(edit("clear", "()V"));
      case ATLAS -> edit("<init>", "(Ljava/util/Map;Ljava/util/HashSet;)V");
      case CORVUS -> edit("<clinit>", "()V");
      case DISTANT -> edit("getCompositedEntity", "(" + IMAGE + IMAGE + IMAGE + "F[F[F[FFFZ)I");
      default -> throw new AssertionError(name);
    };
    return cf.transformClass(model, plan);
  }

  private static ClassTransform edit(String method, String desc) {
    return ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString(method) && m.methodType().equalsString(desc), new CodeTransform() {
          int offset;
          public void accept(CodeBuilder c, CodeElement e) {
            // Removed pixel loops can leave debug entries above the new max_locals.
            if (e instanceof LocalVariable || e instanceof LocalVariableType) return;
            if (e instanceof Instruction i) {
              int pc = offset;
              offset += i.sizeInBytes();
              if (omitPixels(c, method, pc)) return;
              if (i instanceof InvokeInstruction call
                  && call.owner().asInternalName().startsWith("org/lwjgl/opengl/")) {
                redirect(c, call);
                return;
              }
            }
            c.with(e);
          }
        });
  }

  // RGBA storage definitions. Keep ImageIO reads and null branches.
  // Neither resampling nor packing changes the dimensions later passed to the store.
  private static boolean omitPixels(CodeBuilder c, String method, int pc) {
    switch (method) {
      case "getCompositedEntity" -> {
        // The flipped copies and shadow overlays are private to this method. Keep
        // its missing-base return, diagnostics, tint checks and resolution loop.
        if (pc == 169) {
          c.aload(4).iconst_2().faload().pop();
          c.aload(1).aload(5).invokestatic(HERE, "checkLayer", sig("(" + IMAGE + "[F)V"));
          c.aload(2).aload(6).invokestatic(HERE, "checkLayer", sig("(" + IMAGE + "[F)V"));
          c.aload(0).astore(16);
        }
        // Carry the actual dimensions through the original aspect-ratio calculation.
        // Slot 22 holds the scaled width until reused for the generated texture ID.
        if (pc == 1310) c.dup().istore(24);
        if (pc == 1315) c.dup().istore(23);
        if (pc == 1380) c.iload(22).istore(24);
        if (pc == 1733) define(c.iload(24).iload(23));
        return (pc >= 6 && pc < 137) || (pc >= 169 && pc < 1268) || (pc >= 1380 && pc < 1667) || pc == 1726
            || pc == 1729 || (pc >= 1733 && pc < 1755);
      }
      case "<init>" -> {
        // TextureAtlas. Retain the game's packing order, shelf placement,
        // dimensions, padded UV regions and alternate directory keys.
        if (pc == 1296) define(c);
        return (pc >= 626 && pc < 642) || (pc >= 750 && pc < 932) || pc == 1281 || pc == 1284
            || (pc >= 1296 && pc < 1308);
      }
      case "<clinit>" -> {
        // Corvus. Keep the resource probe, unload and alternate image selection.
        if (pc == 363) define(c);
        return (pc >= 158 && pc < 291) || pc == 352 || pc == 355 || (pc >= 363 && pc < 375);
      }
      case "buildAsteroidSwapMap" -> {
        if (ShipMaterials.streaming()) return false;
        if (pc == 1431) c.fload(9).f2i().fload(10).f2i().invokestatic(HERE, "checkSize", sig("(II)V"));
        if (pc == 1667) define(c.sipush((short) 6408).fload(9).f2i().fload(10).f2i());
        return (pc >= 1431 && pc < 1654) || (pc >= 1667 && pc < 1696);
      }
      case "unbuildAsteroidSwapMap" -> {
        if (ShipMaterials.streaming()) return false;
        if (pc == 184)
          c.iload(4).iload(5).aload(6).invokestatic(HERE, "checkCapacity", sig("(IILjava/awt/image/BufferedImage;)V"));
        // Restore original image dimensions, which need not be powers of two.
        if (pc == 359) define(c);
        return (pc >= 184 && pc < 330) || pc == 342 || pc == 345 || (pc >= 359 && pc < 371);
      }
      case "getTexture" -> {
        if (pc == 340) c.iload(14).iload(15).invokestatic(HERE, "checkSize", sig("(II)V")).aload(16).invokestatic(
            ClassDesc.of("java.util.Objects"), "requireNonNull", sig("(Ljava/lang/Object;)Ljava/lang/Object;")).pop();
        if (pc == 602) define(c.sipush((short) 6408).iload(14).iload(15));
        return (pc >= 340 && pc < 589) || (pc >= 602 && pc < 631);
      }
      default -> {
        return false;
      }
    }
  }

  private static MethodTypeDesc sig(String desc) {
    return MethodTypeDesc.ofDescriptor(desc);
  }

  private static void define(CodeBuilder c) {
    c.iconst_0().invokestatic(STORE, "define", sig("(IIIZ)V"));
  }

  private static void redirect(CodeBuilder c, InvokeInstruction call) {
    switch (call.name().stringValue()) {
      case "glBindTexture" -> c.invokestatic(STORE, "bind", sig("(II)V"));
      case "glGenTextures" -> c.invokestatic(STORE, "allocate", sig("()I"));
      case "glDeleteTextures" -> c.invokestatic(STORE, "delete", sig("(I)V"));
      case "glGetTexLevelParameteri" -> c.invokestatic(STORE, "dimension", sig("(III)I"));
      case "glTexImage2D" -> c.invokestatic(ModDevices.class.describeConstable().orElseThrow(), "image", call.typeSymbol());
      case "glGenerateMipmap" -> c.pop();
      case "glTexParameteri" -> c.pop2().pop();
      default -> throw new IllegalStateException("Unexpected Hydrofoil call " + call);
    }
  }
}
