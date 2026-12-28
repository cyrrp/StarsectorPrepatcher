package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.NormalTextureCapture.*;
import static org.objectweb.asm.Opcodes.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.tree.*;

/** Optional arguments are the incoming TextureLoader bytes captured after Faster Rendering. */
public final class NormalTextureCaptureTest {
  public static void main(String[] args) throws Exception {
    var config = Files.createTempFile("normals", ".properties");
    try {
      var runtime = NormalTextureCaptureTest.class.getClassLoader();
      try (var vanilla = runtime.getResourceAsStream(OWNER + ".class")) {
        check(config, runtime, vanilla.readAllBytes());
      }
      for (String file : args) check(config, runtime, Files.readAllBytes(Path.of(file)));
    } finally {
      Files.delete(config);
    }
    System.out.println("OK texture capture, peer composition and mutation rejection");
  }

  private static void check(Path config, ClassLoader runtime, byte[] input) throws Exception {
    Files.writeString(config, "patch.graphicsLibPerSpriteNormalCache=false\npatch.startupLogAggregation=false\n");
    var off = new PrepatcherTransformer(PrepatcherConfig.load(config), runtime);
    if (off.transform(runtime, OWNER, null, null, input) != null) throw new AssertionError("disabled");
    Files.writeString(config, "patch.graphicsLibPerSpriteNormalCache=true\npatch.startupLogAggregation=true\n");
    var on = new PrepatcherTransformer(PrepatcherConfig.load(config), runtime);
    var result = on.transform(runtime, OWNER, null, null, input);
    var patch = new NormalTextureCapture();
    String key = "starsector.prepatcher.patchStatus." + OWNER.replace('/', '.') + ".";
    if (result == null || !patch.match(readClass(result)).alreadyApplied
        || !"APPLIED".equals(System.getProperty(key + "startupLogAggregation"))
        || on.transform(runtime, OWNER, null, null, result) != null
        || !"ALREADY_APPLIED".equals(System.getProperty(key + GraphicsLibPerSpriteNormalCache.ID)))
      throw new AssertionError("composition");
    for (byte[] bytes : new byte[][]{input, result}) {
      String status = key + GraphicsLibPerSpriteNormalCache.ID;
      for (String name : new String[]{"glTexImage2D", "glTexSubImage2D"}) {
        var node = readClass(bytes);
        var vanilla = node.methods.stream()
            .filter(m -> m.desc.equals(VANILLA) && countCalls(m, INVOKEVIRTUAL, OWNER, null, CONVERT) == 1).findFirst()
            .orElseThrow();
        var upload = calls(vanilla, INVOKESTATIC, null, name, null).get(0);
        ((IntInsnNode) previousMeaningful(previousMeaningful(upload))).operand = 5120;
        reject(on, runtime, node, status, "signed " + name);
      }
      if (readClass(bytes).methods.stream().noneMatch(m -> m.name.equals("commitTexture"))) continue;
      for (String mode : new String[]{"pixels", "alias", "dispatch"}) {
        var node = readClass(bytes);
        var commit = node.methods.stream().filter(m -> m.name.equals("commitTexture")).findFirst().orElseThrow();
        var lock = meaningfulInstructions(commit).stream().filter(n -> n.getOpcode() == MONITORENTER).findFirst()
            .orElseThrow();
        var change = new InsnList();
        if (mode.equals("dispatch")) {
          var dispatch = node.methods.stream().filter(m -> m.name.equals("uploadTexture")).findFirst().orElseThrow();
          ((JumpInsnNode) meaningfulInstructions(dispatch).get(2)).setOpcode(IFNE);
        } else {
          change.add(new VarInsnNode(ALOAD, 3));
          if (mode.equals("alias")) change.add(new VarInsnNode(ASTORE, 3));
          else {
            change.add(new FieldInsnNode(GETFIELD, DATA, "buffer", BUF));
            change.add(new InsnNode(ICONST_0));
            change.add(new InsnNode(ICONST_1));
            change.add(new MethodInsnNode(INVOKEVIRTUAL, "java/nio/ByteBuffer", "put", "(IB)Ljava/nio/ByteBuffer;"));
            change.add(new InsnNode(POP));
          }
          commit.instructions.insert(lock, change);
        }
        reject(on, runtime, node, status, mode);
      }
      if (bytes == result) {
        var node = readClass(bytes);
        var commit = node.methods.stream().filter(m -> m.name.equals("commitTexture")).findFirst().orElseThrow();
        ((JumpInsnNode) meaningfulInstructions(commit).get(2)).setOpcode(IFEQ);
        reject(on, runtime, node, status, "DDS guard");
      }
    }
    for (String hook : new String[]{"capture", "decoded", "commit"}) {
      var node = readClass(result);
      if (!hook.equals("capture") && node.methods.stream().noneMatch(m -> m.name.equals("loadTextureData"))) continue;
      for (var method : node.methods)
        for (var call : calls(method, INVOKESTATIC, HOOK, hook, null)) call.name += "changed";
      verifyClass(writeClass(node));
      if (on.transform(runtime, OWNER, null, null, writeClass(node)) != null
          || !"SKIPPED_STRUCTURAL".equals(System.getProperty(key + GraphicsLibPerSpriteNormalCache.ID)))
        throw new AssertionError("accepted malformed " + hook);
    }
  }

  private static void reject(PrepatcherTransformer on, ClassLoader runtime, ClassNode node, String key, String mode) {
    var bytes = writeClass(node);
    verifyClass(bytes);
    System.clearProperty(key);
    on.transform(runtime, OWNER, null, null, bytes);
    if (!"SKIPPED_STRUCTURAL".equals(System.getProperty(key))) throw new AssertionError("accepted " + mode);
  }
}
