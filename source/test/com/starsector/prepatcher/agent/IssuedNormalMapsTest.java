package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.IssuedNormalMaps.TARGET;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.function.Consumer;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Accepts the transformed FR catalog captured immediately before SPP. */
public final class IssuedNormalMapsTest {
  private static final String CACHE = GraphicsLibPerSpriteNormalCache.HOOK;
  private static final String FLAG =
      "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + GraphicsLibPerSpriteNormalCache.ID;
  private static final ClassLoader LOADER = IssuedNormalMapsTest.class.getClassLoader();

  public static void main(String[] args) throws Exception {
    var off = new PrepatcherTransformer(PrepatcherConfig.load(Path.of(args[0])), LOADER);
    var on = new PrepatcherTransformer(PrepatcherConfig.load(null), LOADER);
    require(!off.isTargetEnabled(TARGET) && on.isTargetEnabled(TARGET)
        && PrepatcherTransformer.OPTIONAL_TARGET_CLASSES.contains(TARGET), "shared key and audit");
    for (int i = 1; i < args.length; i++) {
      var input = Files.readAllBytes(Path.of(args[i]));
      require(off.transform(LOADER, TARGET, null, null, input) == null, "disabled");
      require(on.transform(new ClassLoader(LOADER) {}, TARGET, null, null, input) == null
          && "SKIPPED_LOADER".equals(System.getProperty(FLAG)), "wrong owner");
      var hidden = new ClassLoader(null) {};
      require(!IssuedNormalMaps.visible(hidden) && IssuedNormalMaps.visible(LOADER), "runtime visibility");
      try {
        IssuedNormalMaps.constructors(hidden);
        throw new AssertionError("hidden constructors");
      } catch (StructuralMismatchException expected) {}
      IssuedNormalMaps.constructors(LOADER);
      constructorAccess(null);
      constructorAccess("ResourceHandle");
      constructorAccess("ResourceHandleAdapter");
      constructorAccess("getFilePath");
      var original = readClass(input);
      var before = writeClass(original);
      require(new IssuedNormalMaps(null).match(original).plan != null && Arrays.equals(before, writeClass(original)),
          "matcher purity");
      var output = on.transform(LOADER, TARGET, null, null, input);
      require(output != null && "APPLIED".equals(System.getProperty(FLAG)), "transform");
      verifyClass(output);
      var patched = readClass(output);
      require(
          publicApi(patched).equals(publicApi(original)) && new IssuedNormalMaps(null).match(patched).alreadyApplied,
          "postcondition");
      require(on.transform(LOADER, TARGET, null, null, output) == null
          && "ALREADY_APPLIED".equals(System.getProperty(FLAG)), "repeat");

      for (byte[] bytes : new byte[][]{input, output}) {
        reject(bytes,
            n -> onlyField(init(n), PUTFIELD, TARGET, "allLocations", "Ljava/util/List;", "roots").name = "old");
        reject(bytes, n -> ((VarInsnNode) previousMeaningful(
            onlyField(init(n), PUTFIELD, TARGET, "allLocations", "Ljava/util/List;", "roots"))).var = 0);
        reject(bytes, n -> init(n).instructions.insert(new VarInsnNode(ASTORE, 1)));
        reject(bytes, n -> cp(n).name = "notClasspath");
        reject(bytes, n -> calls(read(n), INVOKEINTERFACE, "java/util/List", "add", null).get(1).name = "remove");
        reject(bytes, n -> ((VarInsnNode) previousMeaningful(
            calls(read(n), INVOKESPECIAL, "com/fs/util/container/Pair", "<init>", null).get(1))).var = 8);
        reject(bytes, n -> ((VarInsnNode) previousMeaningful(cp(n))).var = 2);
        reject(bytes, n -> ((JumpInsnNode) nextMeaningful(nextMeaningful(nextMeaningful(cp(n))))).setOpcode(IFNONNULL));
        reject(bytes, n -> calls(read(n), INVOKEINTERFACE, "java/util/List", "isEmpty", "()Z").get(1).name = "size");
        reject(bytes, n -> calls(read(n), INVOKESPECIAL, null, "<init>", null).stream()
            .filter(m -> m.owner.endsWith("/ResourceHandleAdapter")).findFirst().orElseThrow().desc = "()V");
      }
      reject(output, n -> findField(n, "spp$issuedNormals").access &= ~ACC_FINAL);
      reject(output, n -> calls(init(n), INVOKESTATIC, CACHE, "attach", null).get(0).name = "other");
      reject(output, n -> calls(read(n), INVOKESTATIC, CACHE, "offer", null).get(0).desc = "()V");
      reject(output,
          n -> ((LdcInsnNode) previousMeaningful(calls(read(n), INVOKESTATIC, CACHE, "offer", null).get(0))).cst =
              Type.getType(Object.class));
      reject(output,
          n -> ((VarInsnNode) previousMeaningful(
              previousMeaningful(previousMeaningful(calls(read(n), INVOKESTATIC, CACHE, "offer", null).get(0))))).var =
                  2);
      reject(output, n -> {
        var m = init(n);
        var label = new LabelNode();
        m.instructions.insertBefore(requireSingleReturn(m, "constructor"), label);
        m.instructions.insertBefore(onlyField(m, GETFIELD, TARGET, "allLocations", "Ljava/util/List;", "roots"),
            new JumpInsnNode(GOTO, label));
      });
      reject(input, n -> n.access &= ~ACC_PUBLIC);
      reject(input, n -> read(n).access &= ~ACC_PUBLIC);
      reject(output, n -> read(n).access &= ~ACC_PUBLIC);
      reject(output,
          n -> ((VarInsnNode) previousMeaningful(calls(init(n), INVOKESTATIC, CACHE, "attach", null).get(0))).var = 1);
      System.out
          .println("OK issued normals, disabled, visibility, repetition, 30 mutations and private constructors/getter");
    }
  }

  private static void constructorAccess(String hide) throws Exception {
    // A matched call site cannot prove that the loaded post-remap constructor is still public.
    var loader = new ClassLoader(LOADER) {
      void define(String simple) throws Exception {
        String name = TARGET.substring(0, TARGET.lastIndexOf('/') + 1) + simple;
        try (var in = LOADER.getResourceAsStream(name + ".class")) {
          byte[] bytes = in.readAllBytes();
          if ("getFilePath".equals(hide) && simple.equals("ResourceHandleAdapter")) {
            var n = readClass(bytes);
            n.methods.stream().filter(m -> m.name.equals(hide)).forEach(m -> m.access = ACC_PRIVATE);
            bytes = writeClass(n);
          } else if (simple.equals(hide)) {
            var n = readClass(bytes);
            n.methods.stream().filter(m -> m.name.equals("<init>")).forEach(m -> m.access = ACC_PRIVATE);
            bytes = writeClass(n);
          }
          defineClass(name.replace('/', '.'), bytes, 0, bytes.length);
        }
      }
    };
    loader.define("ResourceHandle");
    loader.define("ResourceHandleAdapter");
    try {
      IssuedNormalMaps.constructors(loader);
      require(hide == null, "accepted hidden constructor " + hide);
    } catch (StructuralMismatchException expected) {
      require(hide != null, "rejected original constructors");
    }
  }

  private static MethodNode init(ClassNode n) {
    return requireMethod(n, "<init>", "(Ljava/util/List;)V");
  }
  private static MethodNode read(ClassNode n) {
    return requireMethod(n, "loadInputStreams", "(Ljava/lang/String;)Ljava/util/List;");
  }
  private static MethodInsnNode cp(ClassNode n) {
    return calls(read(n), INVOKEVIRTUAL, "java/lang/ClassLoader", "getResourceAsStream", null).get(0);
  }
  private static void reject(byte[] bytes, Consumer<ClassNode> edit) {
    var n = readClass(bytes);
    edit.accept(n);
    var before = writeClass(n);
    try {
      new IssuedNormalMaps(null).match(n);
      throw new AssertionError("accepted altered catalog");
    } catch (StructuralMismatchException expected) {
      require(Arrays.equals(before, writeClass(n)), "changed rejected input");
    }
  }
  private static void require(boolean value, String message) {
    if (!value) throw new AssertionError(message);
  }
}
