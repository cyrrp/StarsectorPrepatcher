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
  private static final String STATUS = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
  private static final ClassLoader runtime = GraphicsLibPerSpriteNormalCacheTest.class.getClassLoader();
  private static final ClassLoader child = new ClassLoader(runtime) {};
  private static final PrepatcherTransformer transformer = new PrepatcherTransformer(PrepatcherConfig.load(null), runtime);

  public static void main(String[] args) throws Exception {
    var off = new PrepatcherTransformer(PrepatcherConfig.load(Path.of(args[0])), runtime);
    for (int i = 1; i < args.length; i++) {
      try (var jar = new JarFile(args[i]); var input = jar.getInputStream(jar.getJarEntry(TARGET + ".class"))) {
        byte[] original = input.readAllBytes();
        require(!off.isTargetEnabled(TARGET) && off.transform(child, TARGET, null, null, original) == null, "kill switch");
        require(transformer.transform(new ClassLoader(null) {}, TARGET, null, null, original) == null
            && "SKIPPED_LOADER".equals(System.getProperty(STATUS)), "isolated loader");
        check(original);
        System.out.println("OK GraphicsLib normal cache, child loader, kill switch and mutations: " + args[i]);
      }
    }
  }

  private static void check(byte[] original) {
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
    for (String name : new String[]{"begin", "finish", "invalidate", "written"}) {
      var broken = readClass(result);
      for (var method : broken.methods)
        for (var call : calls(method, INVOKESTATIC, "com/fs/starfarer/api/StarsectorPrepatcherNormalCache", name, null))
          call.name = "damaged";
      reject(broken, "broken " + name);
    }
    patched.fields.removeIf(field -> field.name.equals(Markers.PATCH_MARKER_PREFIX + ID));
    reject(patched, "missing marker");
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
