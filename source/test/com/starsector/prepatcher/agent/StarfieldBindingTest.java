package com.starsector.prepatcher.agent;

import com.starsector.prepatcher.agent.bytecode.Markers;
import com.starsector.prepatcher.agent.patch.Match;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Run once per original game JAR. No game class is loaded, including for the mutation fixtures. */
public final class StarfieldBindingTest {
  private static final String BACKGROUND = StarfieldBinding.BACKGROUND;

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String arg : args) check(Path.of(arg));
    System.out.println("OK native starfield binding, rename, ambiguity, cleanup, repeated application, resources");
  }

  private static void check(Path jar) throws Exception {
    Map<String, byte[]> source = new HashMap<>();
    String owner;
    try (var loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, null) {
      @Override
      public Class<?> loadClass(String name) {
        throw new AssertionError("Discovery loaded " + name);
      }

      @Override
      public InputStream getResourceAsStream(String name) {
        if (source.size() >= 2 || !name.endsWith(".class")) throw new AssertionError("Unexpected resource " + name);
        try (InputStream input = super.getResourceAsStream(name)) {
          if (input == null) throw new AssertionError("Missing game resource " + name);
          byte[] bytes = input.readAllBytes();
          source.put(name.substring(0, name.length() - 6), bytes);
          return new ByteArrayInputStream(bytes);
        } catch (java.io.IOException e) {
          throw new AssertionError(e);
        }
      }
    }) {
      Match<String> role = StarfieldBinding.resolve(loader);
      if (role.plan == null || !source.containsKey(role.plan) || source.size() != 2)
        throw new AssertionError("No unique renderer in " + jar + ": " + role.reason);
      owner = role.plan;
    }

    String renamed = "fixture/Parallax";
    byte[] target = rename(source.get(owner), owner, renamed);
    byte[] background = rename(source.get(BACKGROUND), owner, renamed);
    var isolated = Map.of(BACKGROUND, background, renamed, target);
    expect(renamed, StarfieldBinding.resolve(isolated::get));
    reject("NO_MATCH", StarfieldBinding.resolve(name -> name.equals(BACKGROUND) ? background : null));
    reject("READ_ERROR", StarfieldBinding.resolve(name -> new byte[0]));
    byte[] wrongMagic = target.clone();
    wrongMagic[0] = 0;
    reject("READ_ERROR", StarfieldBinding.resolve(Map.of(BACKGROUND, background, renamed, wrongMagic)::get));
    reject("READ_ERROR", StarfieldBinding.resolve(Map.of(BACKGROUND, Arrays.copyOf(background, 10))::get));
    reject("READ_ERROR", StarfieldBinding
        .resolve(Map.of(BACKGROUND, background, renamed, Arrays.copyOf(target, target.length / 2))::get));
    reject("READ_ERROR", StarfieldBinding.resolve(new ClassLoader(null) {
      @Override
      public InputStream getResourceAsStream(String name) {
        return new InputStream() {
          @Override
          public int read() throws java.io.IOException {
            throw new java.io.IOException("Unavailable class source");
          }
        };
      }
    }));
    reject("NO_MATCH", StarfieldBinding.resolve(name -> name.equals(BACKGROUND) ? background : source.get(owner)));

    // Both targets are complete. Make one of the layer accesses use the old type again.
    ClassNode mixed = node(background);
    var render = mixed.methods.stream().filter(m -> m.name.equals("renderStarfield") && m.desc.equals("(FF)V"))
        .findFirst().orElseThrow();
    for (var i : render.instructions) {
      if (i instanceof FieldInsnNode field && field.desc.equals("L" + renamed + ";")
          && field.getNext() instanceof MethodInsnNode call && call.owner.equals(renamed)) {
        field.desc = "L" + owner + ";";
        mixed.fields.stream().filter(f -> f.name.equals(field.name)).findFirst().orElseThrow().desc = field.desc;
        call.owner = owner;
        break;
      }
    }
    var conflicting = Map.of(BACKGROUND, bytes(mixed), owner, source.get(owner), renamed, target);
    reject("AMBIGUOUS", StarfieldBinding.resolve(conflicting::get));

    // Same owner and cleanup code, but the particle getter no longer implements the caller's contract.
    ClassNode near = node(target);
    near.methods.removeIf(m -> m.desc.equals("()[Lcom/fs/graphics/particle/DynamicParticleGroup;"));
    reject("NO_MATCH", StarfieldBinding.resolve(Map.of(BACKGROUND, background, renamed, bytes(near))::get));
    checkIncoming(owner, source);
  }

  private static void checkIncoming(String owner, Map<String, byte[]> source) {
    byte[] target = source.get(owner);
    var transformer = new PrepatcherTransformer(PrepatcherConfig.load(null), null, owner);
    byte[] patched = transform(transformer, owner, target, "APPLIED");
    transform(transformer, owner, patched, "ALREADY_APPLIED");

    ClassNode incoming = node(target);
    MethodNode cleanup = incoming.methods.stream()
        .filter(m -> Arrays.stream(m.instructions.toArray())
            .anyMatch(i -> i instanceof MethodInsnNode call && call.name.equals("removeAll")))
        .findFirst().orElseThrow();
    var copy = new MethodNode(cleanup.access, "otherCleanup", cleanup.desc, cleanup.signature, null);
    cleanup.accept(copy);
    incoming.methods.add(copy);
    transform(transformer, owner, bytes(incoming), "SKIPPED_STRUCTURAL");
    incoming.methods.remove(copy);
    for (var i : cleanup.instructions) {
      if (i instanceof MethodInsnNode call && call.name.equals("removeAll")) call.name = "retainAll";
    }
    byte[] changed = bytes(incoming);
    expect(owner, StarfieldBinding.resolve(Map.of(BACKGROUND, source.get(BACKGROUND), owner, changed)::get));
    transform(transformer, owner, changed, "SKIPPED_STRUCTURAL");
    Markers.addPatchMarker(incoming, "starfieldCleanupBuffers");
    transform(transformer, owner, bytes(incoming), "SKIPPED_STRUCTURAL");

    ClassNode foreignMarker = node(patched);
    foreignMarker.fields.stream().filter(f -> f.name.equals(Markers.PATCH_MARKER_PREFIX + "starfieldCleanupBuffers"))
        .findFirst().orElseThrow().value = "foreign";
    transform(transformer, owner, bytes(foreignMarker), "SKIPPED_STRUCTURAL");
  }

  private static byte[] transform(PrepatcherTransformer transformer, String owner, byte[] input, String expected) {
    String key = "starsector.prepatcher.patchStatus." + owner.replace('/', '.') + ".starfieldCleanupBuffers";
    System.clearProperty(key);
    byte[] result = transformer.transform(null, owner, null, null, input);
    if (!expected.equals(System.getProperty(key)) || (result != null) != expected.equals("APPLIED"))
      throw new AssertionError("Expected " + expected + ", got " + System.getProperty(key));
    return result;
  }

  private static void expect(String owner, Match<String> result) {
    if (!owner.equals(result.plan)) throw new AssertionError("Unexpected target " + result.plan + " " + result.reason);
  }

  private static void reject(String reason, Match<String> result) {
    if (result.plan != null || result.reason == null || !result.reason.startsWith(reason))
      throw new AssertionError("Expected " + reason + ", got " + result.plan + " " + result.reason);
  }

  private static byte[] rename(byte[] input, String from, String to) {
    ClassWriter out = new ClassWriter(0);
    new ClassReader(input).accept(new ClassRemapper(out, new Remapper(Opcodes.ASM9) {
      @Override
      public String map(String name) {
        return name.equals(from) ? to : name;
      }
    }), 0);
    return out.toByteArray();
  }

  private static ClassNode node(byte[] bytes) {
    var node = new ClassNode();
    new ClassReader(bytes).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    return node;
  }

  private static byte[] bytes(ClassNode node) {
    var out = new ClassWriter(0);
    node.accept(out);
    return out.toByteArray();
  }
}
