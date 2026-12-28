package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.GraphicsLibPerSpriteNormalCache.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.bytecode.Markers;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class GraphicsLibPerSpriteNormalCacheTest {
  static final String LWJGL = "org/lwjgl/opengl/GL11";
  static final String FR = "com/genir/renderer/bridge/opengl/GL11";
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
  private static final ClassLoader runtime = GraphicsLibPerSpriteNormalCacheTest.class.getClassLoader();
  private static final ClassLoader child = new ClassLoader(runtime) {};
  private static final PrepatcherTransformer transformer = new PrepatcherTransformer(PrepatcherConfig.load(null), runtime);

  public static void main(String[] args) throws Exception {
    GraphicsLibNormalBlurTest.pixels();
    var off = new PrepatcherTransformer(PrepatcherConfig.load(Path.of(args[0])), runtime);
    for (int i = 1; i < args.length; i++) {
      try (var jar = new JarFile(args[i]); var input = jar.getInputStream(jar.getJarEntry(TARGET + ".class"))) {
        byte[] original = input.readAllBytes();
        require(!off.isTargetEnabled(TARGET) && off.transform(child, TARGET, null, null, original) == null, "kill switch");
        require(transformer.transform(new ClassLoader(null) {}, TARGET, null, null, original) == null
            && "SKIPPED_LOADER".equals(System.getProperty(STATUS)), "isolated loader");
        var hidden = new ClassLoader(runtime) {
          @Override
          protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals("com.fs.starfarer.api.graphics.SpriteAPI")) throw new ClassNotFoundException(name);
            return super.loadClass(name, resolve);
          }
        };
        require(transformer.transform(hidden, TARGET, null, null, original) == null
            && "SKIPPED_LOADER".equals(System.getProperty(STATUS)), "hidden SpriteAPI");
        GraphicsLibNormalTraversalTest.check(check(original, LWJGL), Path.of(args[i]));
        var redirected = readClass(original);
        for (var method : redirected.methods)
          for (var call : calls(method, INVOKESTATIC, LWJGL, null, null)) call.owner = FR;
        GraphicsLibNormalTraversalTest.check(check(writeClass(redirected), FR), Path.of(args[i]));
        System.out.println("OK GraphicsLib normal cache, child loader, kill switch and mutations: " + args[i]);
      }
    }
  }

  private static byte[] check(byte[] original, String gl) {
    GraphicsLibNormalBlurTest.check(original);
    GraphicsLibNormalRasterTest.check(original);
    var patch = new GraphicsLibPerSpriteNormalCache();
    var node = readClass(original);
    byte[] before = writeClass(node);
    var plan = patch.match(node).plan;
    require(plan != null && Arrays.equals(before, writeClass(node)), "read-only match");
    byte[] result = transformer.transform(child, TARGET, null, null, original);
    require(result != null && "APPLIED".equals(System.getProperty(STATUS)), "transform");
    verifyClass(result);
    var patched = readClass(result);
    require(patch.match(patched).alreadyApplied && Markers.hasPatchMarker(patched, ID)
        && publicApi(patched).equals(publicApi(node)), "postcondition");
    require(transformer.transform(child, TARGET, null, null, result) == null
        && "ALREADY_APPLIED".equals(System.getProperty(STATUS)), "repeat");

    for (byte[] bytes : new byte[][]{original, result}) {
      var changed = readClass(bytes);
      var body = changed.methods.stream()
          .filter(m -> m.name.equals(bytes == result ? "spp$generateNormal" : "autoGenNormalMap")).findFirst()
          .orElseThrow();
      var lookup = calls(body, INVOKEINTERFACE, "com/fs/starfarer/api/SettingsAPI", "getSprite", null).get(3);
      var cursor = nextMeaningful(lookup);
      while (cursor.getOpcode() != IFLT) cursor = nextMeaningful(cursor);
      ((JumpInsnNode) cursor).setOpcode(IFGE);
      reject(changed, "inverted empty sprite");
      changed = readClass(bytes);
      body = changed.methods.stream()
          .filter(m -> m.name.equals(bytes == result ? "spp$generateNormal" : "autoGenNormalMap")).findFirst()
          .orElseThrow();
      cursor = calls(body, INVOKEINTERFACE, "com/fs/starfarer/api/SettingsAPI", "getSprite", null).get(0);
      while (cursor.getOpcode() != IFGE) cursor = nextMeaningful(cursor);
      ((JumpInsnNode) cursor).setOpcode(IFLT);
      reject(changed, "inverted warm sprite");
    }
    for (int site = 0; site < 2; site++) {
      var changed = readClass(result);
      var body = changed.methods.stream().filter(m -> m.name.equals("spp$generateNormal")).findFirst().orElseThrow();
      var defer =
          calls(body, INVOKESTATIC, "com/fs/starfarer/api/StarsectorPrepatcherNormalCache", "defer", null).get(site);
      ((JumpInsnNode) nextMeaningful(defer)).setOpcode(site == 0 ? IFNE : IFEQ);
      reject(changed, "inverted defer " + site);
    }
    require(plan.preload() != null && countCalls(patched, -1, GraphicsLibPreload.INDEX, null, null) == 5,
        "preload plan missing");
    for (int site = 0; site < 3; site++) {
      var changed = readClass(original);
      var indexes = patch.match(changed).plan.preload();
      var loop = switch (site) {
        case 0 -> indexes.first();
        case 1 -> indexes.wings();
        default -> indexes.missiles();
      };
      var equal = nextMeaningful(loop);
      while (!(equal instanceof MethodInsnNode m && m.name.equals("contentEquals"))) equal = nextMeaningful(equal);
      ((JumpInsnNode) nextMeaningful(equal)).setOpcode(IFNE);
      var partial = transformer.transform(child, TARGET, null, null, writeClass(changed));
      require(partial != null && "APPLIED".equals(System.getProperty(STATUS))
          && countCalls(readClass(partial), -1, GraphicsLibPreload.INDEX, null, null) == 0
          && patch.match(readClass(partial)).alreadyApplied, "independent normals " + site);
      var broken = readClass(result);
      String loopOwner = site == 0 ? "autoGenMissingNormalMapsInner" : "isAlwaysPreload";
      var holder = broken.methods.stream().filter(body -> body.name.equals(loopOwner)).findFirst().orElseThrow();
      var hook = calls(holder, INVOKESTATIC, GraphicsLibPreload.INDEX, site == 2 ? "missiles" : "wings", null).get(0);
      var key = (VarInsnNode) previousMeaningful(previousMeaningful(hook));
      if (site == 0) holder.instructions.set(key, new InsnNode(ACONST_NULL));
      else key.var = 1;
      reject(broken, "changed preload key " + site);
    }
    for (String method : new String[]{"autoGenMissingNormalMapsInner", "readTextureDataCSVInner"}) {
      var broken = readClass(result);
      var holder = broken.methods.stream().filter(m -> m.name.equals(method)).findFirst().orElseThrow();
      holder.instructions.set(firstExecutable(holder), new InsnNode(ACONST_NULL));
      reject(broken, "missing local index " + method);
    }
    var brokenWrapper = readClass(result);
    var api = brokenWrapper.methods.stream()
        .filter(m -> m.name.equals(GraphicsLibPreload.MAP) && m.desc.equals(GraphicsLibPreload.MAP_DESC)).findFirst()
        .orElseThrow();
    api.instructions.set(meaningfulInstructions(api).get(6), new VarInsnNode(ALOAD, 0));
    reject(brokenWrapper, "public preload wrapper");
    plan.traversal().name = "differentTraversal";
    reject(node, "missing traversal");
    node = readClass(original);
    plan = patch.match(node).plan;
    plan.write().name = "differentWriter";
    reject(node, "missing writer");
    node = readClass(original);
    plan = patch.match(node).plan;
    plan.generate().instructions.insert(plan.flag(), new InsnNode(POP));
    plan.generate().instructions.insert(plan.flag(), plan.flag().clone(null));
    reject(node, "duplicate flag");
    node = readClass(original);
    plan = patch.match(node).plan;
    ((JumpInsnNode) nextMeaningful(plan.flag())).setOpcode(IFEQ);
    reject(node, "inverted decision");
    node = readClass(original);
    plan = patch.match(node).plan;
    ((VarInsnNode) previousMeaningful(plan.write())).var = 40;
    reject(node, "wrong file");
    node = readClass(original);
    plan = patch.match(node).plan;
    fields(plan.generate(), GETSTATIC, "java/lang/Boolean", "TYPE", "Ljava/lang/Class;").get(0).owner = "java/lang/Void";
    reject(node, "writer result discarded");
    node = readClass(original);
    plan = patch.match(node).plan;
    var path = calls(plan.generate(), INVOKESTATIC, TARGET, "filePathForCache", null).get(0);
    ((VarInsnNode) previousMeaningful(previousMeaningful(previousMeaningful(path)))).var = 0;
    reject(node, "wrong sprite key");
    node = readClass(original);
    Markers.addPatchMarker(node, ID);
    node.fields.get(node.fields.size() - 1).value = "foreign";
    reject(node, "foreign marker");
    for (String name : new String[]{"begin", "finish", "invalidate", "save", "written", "defer", "readback", "image",
        "ticket", "size"}) {
      var broken = readClass(result);
      for (var method : broken.methods)
        for (var call : calls(method, INVOKESTATIC, "com/fs/starfarer/api/StarsectorPrepatcherNormalCache", name, null))
          call.name = "damaged";
      reject(broken, "broken " + name);
    }
    node = readClass(original);
    var foreign = readClass(result);
    for (var method : foreign.methods)
      for (var call : calls(method, INVOKESTATIC, HOOK, "image", null)) call.owner = "lab/Other";
    reject(foreign, "arithmetic owner replaced");
    var incomplete = readClass(result);
    incomplete.fields.removeIf(f -> f.name.equals("smo$" + ID + "Mask"));
    reject(incomplete, "lost normal component selection");
    var mapping = patch.match(node).plan.mapping();
    ((JumpInsnNode) nextMeaningful(mapping.preload())).setOpcode(IFEQ);
    reject(node, "inverted preload");
    node = readClass(original);
    mapping = patch.match(node).plan.mapping();
    calls(mapping.method(), INVOKESTATIC, gl, "glDeleteTextures", "(I)V").get(0).name = "other";
    reject(node, "changed deletion");
    for (byte[] bytes : new byte[][]{original, result}) {
      var wrong = readClass(bytes);
      var map =
          wrong.methods.stream().filter(m -> m.name.equals("mapSpriteToMNSWithAutoGen")).findFirst().orElseThrow();
      var delete = calls(map, INVOKESTATIC, gl, "glDeleteTextures", "(I)V").get(0);
      delete.owner = "com/genir/renderer/bridge/commands/GL11";
      reject(wrong, "wrong deletion owner");
      delete.owner = gl;
      delete.itf = true;
      reject(wrong, "interface deletion");
    }
    node = readClass(original);
    mapping = patch.match(node).plan.mapping();
    var debit = fields(mapping.method(), PUTSTATIC, TARGET, "vramUsageBytes", "J").get(0);
    mapping.method().instructions.set(previousMeaningful(debit), new InsnNode(LADD));
    reject(node, "inverted debit");
    node = readClass(original);
    mapping = patch.match(node).plan.mapping();
    ((VarInsnNode) nextMeaningful(mapping.start())).var = 1;
    reject(node, "wrong generation key");
    node = readClass(original);
    mapping = patch.match(node).plan.mapping();
    ((JumpInsnNode) previousMeaningful(mapping.start())).setOpcode(IFNE);
    reject(node, "inverted autoGen");
    for (String gate : new String[]{"preload", "debit"}) {
      var broken = readClass(result);
      var map =
          broken.methods.stream().filter(m -> m.name.equals("mapSpriteToMNSWithAutoGen")).findFirst().orElseThrow();
      var target = gate.equals("preload")
          ? calls(map, INVOKESTATIC, "org/dark/shaders/util/GraphicsLibSettings", "preloadAllMaps", "()Z").get(0)
          : fields(map, GETSTATIC, TARGET, "vramUsageBytes", "J").get(0);
      AbstractInsnNode jump = previousMeaningful(target);
      if (gate.equals("preload")) while (jump.getOpcode() != IFEQ) jump = previousMeaningful(jump);
      ((JumpInsnNode) jump).setOpcode(gate.equals("preload") ? IFNE : IFEQ);
      reject(broken, "inverted deferred " + gate);
    }
    patched.fields.removeIf(field -> field.name.equals(Markers.PATCH_MARKER_PREFIX + ID));
    reject(patched, "missing marker");
    return result;
  }

  private static void reject(ClassNode node, String label) {
    byte[] bytes = writeClass(node);
    verifyClass(bytes);
    System.clearProperty(STATUS);
    require(transformer.transform(child, TARGET, null, null, bytes) == null
        && "SKIPPED_STRUCTURAL".equals(System.getProperty(STATUS)), label + ": " + System.getProperty(STATUS));
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new AssertionError(message);
  }
}
