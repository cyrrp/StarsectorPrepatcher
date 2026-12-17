package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.bytecode.Markers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class FollowDefaultAudioDeviceTest {
  private static final String TARGET = FollowDefaultAudioDevice.TARGET;

  public static void main(String[] args) throws Exception {
    for (String path : args) {
      try (var jar = new JarFile(path); var input = jar.getInputStream(jar.getJarEntry(TARGET + ".class"))) {
        check(input.readAllBytes());
      }
    }
    System.out.println("OK OpenAL lifecycle, damaged input, loader and kill switch: " + args.length);
  }

  private static void check(byte[] original) throws Exception {
    var patch = new FollowDefaultAudioDevice();
    var node = readClass(original);
    var match = patch.match(node);
    require(match.plan != null, "unrecognized AL: " + match.reason);
    patch.mutate(match.plan);
    Markers.addPatchMarker(node, "followDefaultAudioDevice");
    var bytes = writeClass(node);
    verifyClass(bytes);
    require(patch.match(readClass(bytes)).alreadyApplied, "incomplete postcondition");
    require(publicApi(node).equals(publicApi(readClass(original))), "API changed");
    for (String hook : new String[]{"prefer", "start", "stop"}) {
      var damaged = readClass(bytes);
      for (var method : damaged.methods)
        for (var call : calls(method, INVOKESTATIC, "com/fs/starfarer/api/StarsectorPrepatcherAudio", hook, null))
          method.instructions.remove(call);
      var refusal = patch.match(damaged);
      require(!refusal.alreadyApplied && refusal.plan == null, "accepted missing " + hook);
    }
    var broken = readClass(original);
    var plan = patch.match(broken).plan;
    plan.paths().name = "differentSearch";
    require(patch.match(broken).plan == null, "accepted unknown lookup");
    var loader = FollowDefaultAudioDeviceTest.class.getClassLoader();
    var config = PrepatcherConfig.load(null);
    var transformer = new PrepatcherTransformer(config, loader);
    if (config.followDefaultAudioDevice) {
      require(transformer.transform(new ClassLoader(loader) {}, TARGET, null, null, original) == null, "foreign loader");
      byte[] patched = transformer.transform(loader, TARGET, null, null, original);
      require(patched != null && patch.match(readClass(patched)).alreadyApplied, "envelope");
      require(transformer.transform(loader, TARGET, null, null, patched) == null, "double patch");
    } else {
      require(transformer.transform(loader, TARGET, null, null, original) == null, "unsupported OS");
    }
    Path off = Files.createTempFile("audio-off", ".properties");
    try {
      Files.writeString(off, "patch.followDefaultAudioDevice=false\n");
      var disabled = new PrepatcherTransformer(PrepatcherConfig.load(off), loader);
      require(disabled.transform(loader, TARGET, null, null, original) == null, "disabled");
    } finally {
      Files.delete(off);
    }
  }

  private static void require(boolean valid, String message) {
    if (!valid) throw new AssertionError(message);
  }
}
