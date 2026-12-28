package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.*;
import org.objectweb.asm.tree.*;
import java.util.*;

public final class NormalTextureCapture implements StructuredPatch<NormalTextureCapture.Plan> {
  static final String OWNER = "com/fs/graphics/TextureLoader";
  static final String TEX = "com/fs/graphics/Texture";
  static final String TEXTURE = "L" + TEX + ";";
  static final String DATA = "com/genir/renderer/overrides/loading/textures/TextureData";
  static final String BUF = "Ljava/nio/ByteBuffer;";
  static final String HOOK = "com/fs/starfarer/api/StarsectorPrepatcherTextureSources";
  static final String DESC = "(Ljava/lang/Object;" + BUF + ")V";
  static final String VANILLA = "(" + TEXTURE + "Ljava/lang/String;IIIIZ)" + TEXTURE;
  static final String CONVERT = "(Ljava/awt/image/BufferedImage;" + TEXTURE + ")" + BUF;
  static final String FR = "(Ljava/lang/String;Ljava/lang/String;L" + DATA + ";I)" + TEXTURE;
  static final String DECODE = "(Ljava/lang/Object;Ljava/nio/ByteBuffer;IIZ)V";
  static final String COMMIT = "(Ljava/lang/Object;Ljava/lang/Object;)V";
  private static final String UPLOAD = "(ILjava/lang/String;L" + DATA + ";)V";
  private static final String DISPATCH = "(Ljava/lang/String;IL" + DATA + ";)V";
  private static final String[] DATA_FIELDS = {"buffer", "width", "height", "hasAlpha"};
  private static String descriptor(String field) {
    return switch (field) {
      case "buffer" -> BUF;
      case "hasAlpha" -> "Z";
      default -> "I";
    };
  }
  record Plan(MethodNode vanilla, VarInsnNode store, AbstractInsnNode cleanup, MethodNode fr, AbstractInsnNode exit,
      MethodNode commit) {
  }

  public Match<Plan> match(ClassNode node) {
    if (!node.name.equals(OWNER)) return Match.incompatible("texture loader owner");
    var vanilla = only(
        node.methods.stream()
            .filter(m -> m.desc.equals(VANILLA) && countCalls(m, INVOKEVIRTUAL, OWNER, null, CONVERT) == 1).toList(),
        "texture conversion");
    var convert = only(calls(vanilla, INVOKEVIRTUAL, OWNER, null, CONVERT), "pixels");
    requireVar(previousMeaningful(convert), ALOAD, 1, "texture");
    var store = requireVar(nextMeaningful(convert), ASTORE, "buffer");
    var clean = only(calls(vanilla, INVOKESTATIC, OWNER, null, "(" + BUF + "Ljava/lang/String;)V"), "buffer cleanup");
    requireVar(previousMeaningful(clean), ALOAD, 2, "path");
    var cleanup = previousMeaningful(previousMeaningful(clean));
    requireVar(cleanup, ALOAD, store.var, "uploaded buffer");
    var fr = optionalMethod(node, "newVanillaTextureHandler", FR);
    String graphics = fr == null ? "org/lwjgl/opengl/GL11" : "com/genir/renderer/bridge/opengl/GL11";
    var image = requireVar(previousMeaningful(previousMeaningful(convert)), ALOAD, "converted image");
    var rgb = requireVar(previousMeaningful(previousMeaningful(image)), ISTORE, "RGB format");
    var skip = requireJump(previousMeaningful(previousMeaningful(rgb)), GOTO, "RGBA branch");
    var rgba = previousMeaningful(skip);
    requireVar(rgba, ISTORE, rgb.var, "RGBA format");
    var alpha = requireJump(previousMeaningful(previousMeaningful(rgba)), IFEQ, "RGB branch");
    requireCall(asMethod(previousMeaningful(alpha), "color model"), INVOKEVIRTUAL, "java/awt/image/ColorModel",
        "hasAlpha", "()Z", "alpha channel");
    if (!isIntegerLdc(previousMeaningful(rgb), 6407) || !isIntegerLdc(previousMeaningful(rgba), 6408)
        || nextMeaningful(alpha.label) != previousMeaningful(rgb)
        || nextMeaningful(skip.label) != previousMeaningful(image)
        || hasExternalControlFlowEntry(vanilla, alpha, convert))
      throw mismatch("RGB/RGBA selection");
    for (String upload : List.of("glTexImage2D", "glTexSubImage2D")) {
      var call = only(calls(vanilla, INVOKESTATIC, graphics, upload, "(IIIIIIII" + BUF + ")V"), upload);
      requireVar(previousMeaningful(call), ALOAD, store.var, "uploaded buffer");
      var type = previousMeaningful(previousMeaningful(call));
      requireVar(previousMeaningful(type), ILOAD, rgb.var, "uploaded format");
      if (!isIntegerLdc(type, 5121) || call.itf
          || vanilla.instructions.indexOf(call) <= vanilla.instructions.indexOf(store)
          || vanilla.instructions.indexOf(call) >= vanilla.instructions.indexOf(cleanup))
        throw mismatch("upload order");
    }
    int hooks = countCalls(node, -1, HOOK, null, null);
    AbstractInsnNode ret = null;
    MethodNode commit = null;
    if (fr != null) {
      commit = requireMethod(node, "commitTexture", "(Ljava/lang/String;Ljava/lang/String;L" + DATA + ";Z)" + TEXTURE);
      transfer(node, commit, fr, hooks != 0);
      var ctor = only(calls(fr, INVOKESPECIAL, TEX, "<init>", "(IILjava/lang/String;)V"), "FR texture");
      var texture = requireVar(nextMeaningful(ctor), ASTORE, "FR texture");
      for (var pair : Map.of("imageWidth", "setWidth", "imageHeight", "setHeight", "width", "setTextureWidth", "height",
          "setTextureHeight").entrySet()) {
        var field = only(fields(fr, GETFIELD, DATA, pair.getKey(), "I"), "FR size");
        requireVar(previousMeaningful(field), ALOAD, 3, "FR data");
        requireVar(previousMeaningful(previousMeaningful(field)), ALOAD, texture.var, "FR texture");
        requireCall(asMethod(nextMeaningful(field), "FR geometry"), INVOKEVIRTUAL, TEX, pair.getValue(), "(I)V",
            "FR size");
      }
      ret = onlyInsn(opcodeReturns(fr, ARETURN, "FR texture"), "FR return");
      var n = previousMeaningful(ret);
      if (hooks != 0) {
        requireCall(asMethod(n, "FR upload"), INVOKESTATIC, HOOK, "commit", COMMIT, "FR capture");
        requireVar(n = previousMeaningful(n), ALOAD, 3, "FR data");
        if ((n = previousMeaningful(n)).getOpcode() != DUP) return Match.incompatible("FR capture stack");
        n = previousMeaningful(n);
      }
      requireVar(n, ALOAD, texture.var, "FR result");
      if (hasExternalControlFlowEntry(fr, n, ret)) return Match.incompatible("FR return flow");
    }
    if (hooks != 0) {
      var n = previousMeaningful(previousMeaningful(previousMeaningful(cleanup)));
      requireVar(n, ALOAD, 1, "texture");
      if (hooks != (fr == null ? 1 : 3)) return Match.incompatible("texture hooks");
      requireVar(n = nextMeaningful(n), ALOAD, store.var, "pixels");
      requireCall(asMethod(nextMeaningful(n), "capture"), INVOKESTATIC, HOOK, "capture", DESC, "texture capture");
      return Match.alreadyApplied("texture sources");
    }
    return Match.plan(new Plan(vanilla, store, cleanup, fr, ret, commit));
  }

  // Both ordinary PNGs and AFAP hits arrive here before FR acquires executorLock.
  private static void transfer(ClassNode owner, MethodNode commit, MethodNode fr, boolean patched) {
    var start = firstExecutable(commit);
    if (patched) {
      requireVar(start, ALOAD, 3, "FR data");
      var dds = nextMeaningful(start);
      requireCall(asMethod(dds, "DDS"), INVOKEVIRTUAL, DATA, "isDDS", "()Z", "FR DDS");
      var skip = requireJump(nextMeaningful(dds), IFNE, "DDS exclusion");
      var p = nextMeaningful(skip);
      requireVar(p, ALOAD, 3, "FR identity");
      for (String field : DATA_FIELDS) {
        requireVar(p = nextMeaningful(p), ALOAD, 3, "FR data");
        requireField(p = nextMeaningful(p), GETFIELD, DATA, field, descriptor(field), "FR " + field);
      }
      var hook = nextMeaningful(p);
      requireCall(asMethod(hook, "FR hook"), INVOKESTATIC, HOOK, "decoded", DECODE, "FR capture");
      if (nextMeaningful(hook) != nextMeaningful(skip.label) || hasExternalControlFlowEntry(commit, start, hook))
        throw mismatch("FR capture flow");
      start = nextMeaningful(hook);
    }
    var upload = only(calls(commit, INVOKEVIRTUAL, OWNER, "uploadTexture", UPLOAD), "FR upload");
    var wrap = only(calls(commit, INVOKEVIRTUAL, OWNER, fr.name, FR), "FR publication");
    var input = previousMeaningful(upload);
    var output = previousMeaningful(previousMeaningful(wrap));
    requireVar(input, ALOAD, 3, "FR upload data");
    requireVar(output, ALOAD, 3, "FR publication data");
    var id = requireVar(previousMeaningful(wrap), ILOAD, "FR texture id");
    requireVar(previousMeaningful(previousMeaningful(input)), ILOAD, id.var, "FR upload id");
    if (upload.itf || wrap.itf || commit.instructions.indexOf(upload) >= commit.instructions.indexOf(wrap))
      throw mismatch("FR upload order");
    for (var n = start; n != null; n = nextMeaningful(n))
      if (n instanceof VarInsnNode v && v.var == 3 && n != input && n != output)
        throw mismatch("FR data escaped before publication");

    var dispatch = requireMethod(owner, "uploadTexture", UPLOAD);
    var code = meaningfulInstructions(dispatch);
    if (code.size() != 13 || !dispatch.tryCatchBlocks.isEmpty()) throw mismatch("FR upload dispatch");
    requireVar(code.get(0), ALOAD, 3, "FR DDS data");
    requireCall(asMethod(code.get(1), "DDS"), INVOKEVIRTUAL, DATA, "isDDS", "()Z", "FR DDS");
    if (nextMeaningful(requireJump(code.get(2), IFEQ, "PNG").label) != code.get(8)
        || nextMeaningful(requireJump(code.get(7), GOTO, "DDS").label) != code.get(12)
        || code.get(12).getOpcode() != RETURN)
      throw mismatch("FR upload branches");
    for (int i : new int[]{3, 8}) {
      requireVar(code.get(i), ALOAD, 2, "FR path");
      requireVar(code.get(i + 1), ILOAD, 1, "FR texture");
      requireVar(code.get(i + 2), ALOAD, 3, "FR data");
      requireCall(asMethod(code.get(i + 3), "FR upload"), INVOKESTATIC,
          "com/genir/renderer/overrides/loading/textures/" + (i == 3 ? "DDSIntegration" : "TextureBuilder"),
          "uploadTexture", DISPATCH, "FR upload");
    }
  }

  public PatchReport mutate(Plan plan) {
    var capture = new InsnList();
    capture.add(new VarInsnNode(ALOAD, 1));
    capture.add(new VarInsnNode(ALOAD, plan.store.var));
    capture.add(new MethodInsnNode(INVOKESTATIC, HOOK, "capture", DESC));
    plan.vanilla.instructions.insertBefore(plan.cleanup, capture);
    if (plan.fr != null) {
      var fr = new InsnList();
      fr.add(new InsnNode(DUP));
      fr.add(new VarInsnNode(ALOAD, 3));
      fr.add(new MethodInsnNode(INVOKESTATIC, HOOK, "commit", COMMIT));
      var decode = new InsnList();
      var skip = new LabelNode();
      decode.add(new VarInsnNode(ALOAD, 3));
      decode.add(new MethodInsnNode(INVOKEVIRTUAL, DATA, "isDDS", "()Z"));
      decode.add(new JumpInsnNode(IFNE, skip));
      decode.add(new VarInsnNode(ALOAD, 3));
      for (String field : DATA_FIELDS) {
        decode.add(new VarInsnNode(ALOAD, 3));
        decode.add(new FieldInsnNode(GETFIELD, DATA, field, descriptor(field)));
      }
      decode.add(new MethodInsnNode(INVOKESTATIC, HOOK, "decoded", DECODE));
      decode.add(skip);
      decode.add(new FrameNode(F_SAME, 0, null, 0, null));
      plan.commit.instructions.insert(decode);
      plan.fr.instructions.insertBefore(plan.exit, fr);
    }
    var report = new PatchReport();
    report.add("texture source", plan.fr == null ? 1 : 3);
    return report;
  }

  private static ClassNode read(ClassLoader loader, String name) throws Exception {
    try (var in = loader.getResourceAsStream(name + ".class")) {
      var node = readClass(in.readAllBytes());
      if (!node.name.equals(name)) throw new IllegalStateException(name);
      return node;
    }
  }

  public static java.lang.reflect.Method lookup(ClassLoader loader) throws Exception {
    var sprite = read(loader, "com/fs/graphics/Sprite");
    var ctor = requireMethod(sprite, "<init>", "(Ljava/lang/String;)V");
    var get = only(calls(ctor, INVOKESTATIC, null, null, "(Ljava/lang/String;)" + TEXTURE), "texture lookup");
    requireVar(previousMeaningful(get), ALOAD, 1, "texture name");
    requireCall((MethodInsnNode) nextMeaningful(get), INVOKEVIRTUAL, sprite.name, "setTexture", "(" + TEXTURE + ")V",
        "lookup result");
    var owner = read(loader, get.owner);
    var method = requireMethod(owner, get.name, get.desc);
    var code = meaningfulInstructions(method);
    var maps = fields(method, GETSTATIC, owner.name, null, "Ljava/util/Map;");
    if (method.access != (ACC_PUBLIC | ACC_STATIC) || maps.size() != 2 || !method.tryCatchBlocks.isEmpty()
        || !maps.get(0).name.equals(maps.get(1).name) || code.size() != 11 || code.get(0) != maps.get(0)
        || code.get(6) != maps.get(1) || nextMeaningful(requireJump(code.get(3), IFNE, "lookup").label) != maps.get(1)
        || code.get(4).getOpcode() != ACONST_NULL || code.get(5).getOpcode() != ARETURN
        || !(code.get(9) instanceof TypeInsnNode cast) || cast.getOpcode() != CHECKCAST || !cast.desc.equals(TEX)
        || code.get(10).getOpcode() != ARETURN)
      throw new IllegalStateException("unknown texture repository");
    requireVar(code.get(1), ALOAD, 0, "lookup");
    requireVar(code.get(7), ALOAD, 0, "lookup");
    requireCall((MethodInsnNode) code.get(2), INVOKEINTERFACE, "java/util/Map", "containsKey", "(Ljava/lang/Object;)Z",
        "lookup");
    requireCall((MethodInsnNode) code.get(8), INVOKEINTERFACE, "java/util/Map", "get",
        "(Ljava/lang/Object;)Ljava/lang/Object;", "lookup");
    return Class.forName(owner.name.replace('/', '.'), false, loader).getMethod(get.name, String.class);
  }
}
