package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.*;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.List;
import java.util.Random;
import java.util.jar.JarFile;
import org.json.JSONArray;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.*;

/** Compare the native parser, including its partially consumed row on error, in separate loaders. */
public final class CsvRowDiagnosticTest {
  private static final String DESC = "(Ljava/lang/String;)Lorg/json/JSONArray;";

  public static void main(String[] args) throws Exception {
    try (var jar = new JarFile(args[0])) {
      String target = jar.getEntry(CSV_LINUX + ".class") == null ? CSV_CORE : CSV_LINUX;
      byte[] raw = jar.getInputStream(jar.getJarEntry(target + ".class")).readAllBytes();
      var config = Files.createTempFile("csv-diagnostic", ".properties");
      try {
        Files.writeString(config, "patch.csvRowDiagnostic=false\n");
        var off = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
        if (off.transform(null, target, null, null, raw) != null) throw new AssertionError("disabled");
        Files.writeString(config, "patch.csvRowDiagnostic=true\n");
        var on = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
        if (args.length == 2) {
          byte[] fr = Files.readAllBytes(java.nio.file.Path.of(args[1]));
          if (off.transform(null, target, null, null, fr) != null) throw new AssertionError("disabled FR");
          fastRendering(jar, target, on, raw, fr);
          return;
        }
        var changed = apply(on, target, raw, "APPLIED");
        verifyClass(changed);
        apply(on, target, changed, "ALREADY_APPLIED");
        compare(parser(jar, target, raw), parser(jar, target, changed));
        for (int i = 0; i < 10; i++) {
          for (byte[] state : List.of(raw, changed)) {
            byte[] altered = mutate(state, i);
            parser(jar, target, altered);
            apply(on, target, altered, "SKIPPED_STRUCTURAL");
          }
        }
      } finally {
        Files.deleteIfExists(config);
      }
      System.out.println("OK CSV " + target + ", 2008 comparisons and 20 structural refusals");
    }
  }

  private static void fastRendering(JarFile jar, String target, PrepatcherTransformer on,
      byte[] raw, byte[] input) throws Exception {
    boolean split = readClass(input).methods.stream().anyMatch(m -> m.name.equals("parseCSV"));
    byte[] output = apply(on, target, input, split ? "NOT_NEEDED" : "APPLIED");
    compare(parser(jar, target, raw), parser(jar, target, output == null ? input : output));
    if (split) {
      for (int i = 0; i < 4; i++) {
        var node = readClass(input);
        var load = node.methods.stream().filter(m -> m.desc.equals(DESC)).findFirst().orElseThrow();
        var parse = node.methods.stream().filter(m -> m.name.equals("parseCSV")).findFirst().orElseThrow();
        var format = calls(parse, INVOKEVIRTUAL, "org/json/JSONObject", "toString", null).get(0);
        switch (i) {
          case 0 -> load.instructions.set(previousMeaningful(calls(load, INVOKESTATIC, target, "parseCSV", null).get(0)),
              new InsnNode(ICONST_0));
          case 1 -> parse.instructions.set(previousMeaningful(format), new InsnNode(ICONST_1));
          case 2 -> ((InvokeDynamicInsnNode) nextMeaningful(format)).bsmArgs[0] = "\001 missing \001";
          case 3 -> {
            var row = node.methods.stream().filter(m -> m.name.equals("csvRow")).findFirst().orElseThrow();
            var eager = new InsnList();
            eager.add(new InsnNode(DUP));
            eager.add(new InsnNode(ICONST_2));
            eager.add(format.clone(null));
            eager.add(new InsnNode(POP));
            row.instructions.insertBefore(meaningfulInstructions(row).stream()
                .filter(n -> n.getOpcode() == ARETURN).findFirst().orElseThrow(), eager);
          }
        }
        var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        byte[] altered = writer.toByteArray();
        parser(jar, target, altered);
        apply(on, target, altered, "SKIPPED_STRUCTURAL");
      }
    }
    System.out.println("OK CSV with Fast Rendering " + target + ", 2008 comparisons, split=" + split);
  }

  private static byte[] apply(PrepatcherTransformer t, String target, byte[] input, String expected) {
    String key = "starsector.prepatcher.patchStatus." + target.replace('/', '.') + ".csvRowDiagnostic";
    System.clearProperty(key);
    byte[] result = t.transform(null, target, null, null, input);
    if (!expected.equals(System.getProperty(key)) || (result != null) != expected.equals("APPLIED"))
      throw new AssertionError(expected + " for " + target + ", got " + System.getProperty(key));
    return result;
  }

  private static Method parser(JarFile game, String target, byte[] input) throws Exception {
    String name = target.replace('/', '.');
    ClassLoader loader = new ClassLoader(CsvRowDiagnosticTest.class.getClassLoader()) {
      @Override protected Class<?> loadClass(String n, boolean resolve) throws ClassNotFoundException {
        if (!n.equals(name) && !n.startsWith(name + "$")) return super.loadClass(n, resolve);
        try {
          byte[] bytes = input;
          if (!n.equals(name)) {
            try (var in = game.getInputStream(game.getJarEntry(n.replace('.', '/') + ".class"))) {
              bytes = in.readAllBytes();
            }
          }
          return defineClass(n, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(n, e);
        }
      }
    };
    return Class.forName(name, true, loader).getMethod(target.equals(CSV_LINUX) ? "o00000" : "super", String.class);
  }

  private static String parse(Method parser, String text) throws Exception {
    try {
      return ((JSONArray) parser.invoke(null, text)).toString();
    } catch (InvocationTargetException e) {
      if (e.getCause() instanceof Error error) throw error;
      return e.getCause().getClass().getName() + "/" + e.getCause().getMessage();
    }
  }

  private static void same(Method before, Method after, String text) throws Exception {
    String expected = parse(before, text), actual = parse(after, text);
    if (!expected.equals(actual)) throw new AssertionError(text + "\n" + expected + "\n" + actual);
  }

  private static void compare(Method before, Method after) throws Exception {
    for (String text : List.of("", "a,b", "id,b\n", "a,b\na,\"b", "id,name\n1,foo\n2,bar\"x\n",
        "x\r\n#comment\r\n\"a\",\"b\"", "id,id,x,\n1,2,3\n4,\r\n", "id,x\na,first\nb,\"unfinished"))
      same(before, after, text);
    var random = new Random(91);
    String alphabet = "a$A\t, ,#\"\"x\r\n1б★\n,";
    for (int i = 0; i < 2000; i++) {
      var text = new StringBuilder("id,x,y,z\n");
      for (int n = random.nextInt(90); n >= 0; n--) text.append(alphabet.charAt(random.nextInt(alphabet.length())));
      same(before, after, text.toString());
    }
  }

  private static byte[] mutate(byte[] bytes, int variant) {
    var node = readClass(bytes);
    var method = node.methods.stream().filter(m -> m.desc.equals(DESC)
        && countStringConstants(m, "], last added row:\n") > 0).findFirst().orElseThrow();
    var code = method.instructions;
    var states = meaningfulInstructions(method).stream().filter(n -> n.getOpcode() == GETSTATIC)
        .map(FieldInsnNode.class::cast).toList();
    var last = states.get(states.size() - 1);
    var increment = nextMeaningful(((JumpInsnNode) nextMeaningful(nextMeaningful(last))).label);
    switch (variant) {
      case 0 -> last.name = states.get(2).name;
      case 1 -> {
        // The loop can now keep writing into a row already appended to the array.
        var out = new LabelNode();
        var edit = new InsnList();
        edit.add(new VarInsnNode(ALOAD, 13));
        edit.add(last.clone(null));
        edit.add(new JumpInsnNode(IF_ACMPNE, out));
        edit.add(states.get(2).clone(null));
        edit.add(new VarInsnNode(ASTORE, 13));
        edit.add(out);
        code.insert(increment, edit);
      }
      case 2, 3, 4 -> {
        code.insert(increment, new InsnNode(POP));
        code.insert(increment, new VarInsnNode(ALOAD, variant == 2 ? 6 : variant == 3 ? 1 : 10));
      }
      case 5 -> {
        var cell = calls(method, INVOKEVIRTUAL, "org/json/JSONObject", "put", null).get(0);
        code.insertBefore(cell, new MethodInsnNode(INVOKEVIRTUAL, "java/lang/String", "trim", "()Ljava/lang/String;", false));
      }
      case 6 -> {
        var put = calls(method, INVOKEVIRTUAL, "org/json/JSONArray", "put", null).get(0);
        code.insertBefore(put, new InsnNode(ACONST_NULL));
        code.insertBefore(put, new InsnNode(SWAP));
        code.insertBefore(put, new InsnNode(POP));
      }
      case 7 -> ((IincInsnNode) increment).incr = 2;
      case 8 -> ((LdcInsnNode) meaningfulInstructions(method).stream()
          .filter(n -> isStringLdc(n, "], last added row:\n")).findFirst().orElseThrow()).cst = "other";
      case 9 -> {
        var format = calls(method, INVOKEVIRTUAL, "org/json/JSONObject", "toString", null);
        if (format.isEmpty())
          calls(method, INVOKESTATIC, "com/fs/starfarer/api/StarsectorPrepatcherHooks", "csvLastRow", null)
              .get(0).name = "otherRow";
        else code.set(previousMeaningful(format.get(0)), new InsnNode(ICONST_1));
      }
      default -> throw new AssertionError(variant);
    }
    var writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
    node.accept(writer);
    return writer.toByteArray();
  }
}
