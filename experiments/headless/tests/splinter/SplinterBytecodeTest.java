package com.starsector.prepatcher.headless.compat;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public class SplinterBytecodeTest {
  public static void main(String[] args) throws Exception {
    var cf = ClassFile.of();
    var transform = DamageTrackers.SPLINTER;
    String target = SplinterTick.TARGET;
    byte[] input;
    try (var stream = ClassLoader.getSystemResourceAsStream(target + ".class")) {
      input = stream.readAllBytes();
    }
    var output = transform.transform(null, target, null, null, input);
    var errors = cf.verify(output);
    if (!errors.isEmpty()) throw new AssertionError(errors);
    var model = cf.parse(output);
    var original = cf.parse(input);
    int timers = 0;
    for (var m : model.methods()) {
      if (m.methodName().stringValue().startsWith("render")) throw new AssertionError(m);
      if (m.methodName().equalsString("advanceDelayedDamage") && m.methodType().equalsString("(F)V")) timers++;
      var body = m.code().orElseThrow();
      if (m.methodName().equalsString("explode")) {
        var old =
            original.methods().stream().filter(a -> a.methodName().equalsString("explode")).findFirst().orElseThrow();
        if (!Arrays.equals(((CodeAttribute) old.code().orElseThrow()).codeArray(), ((CodeAttribute) body).codeArray()))
          throw new AssertionError("explosion changed");
      }
      for (var e : body) {
        if (!(e instanceof InvokeInstruction call)) continue;
        switch (call.name().stringValue()) {
          case "getSprite", "renderAtCenter", "getElapsedInLastFrame", "advanceDelayedDamage" ->
            throw new AssertionError(call);
        }
      }
    }
    if (timers != 1) throw new AssertionError("missing delayed damage callback");
    DamageTrackers.check();
    write(Path.of(args[0]), output);
    // Force success at exactly the same arc chance site in both fixtures, avoiding a flaky arc count.
    var force = ClassTransform.transformingMethodBodies(
        m -> m.methodName().equalsString("emitArcs") || m.methodName().equalsString("renderSprite"), (builder, e) -> {
          if (e instanceof InvokeInstruction call && call.owner().asInternalName().equals("java/lang/Math")
              && call.name().equalsString("random"))
            builder.dconst_0();
          else builder.with(e);
        });
    write(Path.of(args[0], "forced"), cf.transformClass(model, force));
    write(Path.of(args[0], "reference"), cf.transformClass(original, force));
    try {
      transform.transform(null, target, null, null, output);
      throw new AssertionError("second rewrite accepted");
    } catch (IllegalStateException expected) {
      // The moved methods are absent.
    }
    try {
      DamageTrackers.check();
      throw new AssertionError("Failed transform not reported");
    } catch (IllegalStateException expected) {
      if (!(expected.getCause() instanceof IllegalStateException)) throw expected;
    }
  }

  private static void write(Path dir, byte[] bytes) throws Exception {
    var file = dir.resolve(SplinterTick.TARGET + ".class");
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }
}
