package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.LOADING_UTILS;
import static com.starsector.prepatcher.agent.bytecode.Names.HOOKS;
import static com.starsector.prepatcher.agent.bytecode.Queries.calls;
import static com.starsector.prepatcher.agent.bytecode.Queries.methods;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Exercise the original public entry point and the transformed implementation in the same class. */
public final class LoadingTextReaderTest {
  private static final String DESC = "(Ljava/io/InputStream;)Ljava/lang/String;";
  private static final String STATUS =
      "starsector.prepatcher.patchStatus." + LOADING_UTILS.replace('/', '.') + ".loadingTextReader";

  public static void main(String[] args) throws Throwable {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    Path config = Files.createTempFile("loading-text-reader", ".properties");
    try {
      Files.writeString(config, "patch.loadingTextReader=true\npatch.startupLogAggregation=false\npatch.startupJsonDocuments=false\n");
      var transformer = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
      for (String arg : args) {
        try (JarFile jar = new JarFile(arg);
            InputStream in = jar.getInputStream(jar.getJarEntry(LOADING_UTILS + ".class"))) {
          check(transformer, in.readAllBytes());
        }
      }
    } finally {
      Files.deleteIfExists(config);
    }
    System.out.println("OK loading text reader native wrapper, BOM/CRLF, repeat, duplicate, altered delegate");
  }

  private static void check(PrepatcherTransformer transformer, byte[] input) throws Throwable {
    ClassNode original = parse(input);
    var readers =
        original.methods.stream().filter(m -> (m.access & Opcodes.ACC_STATIC) != 0 && DESC.equals(m.desc)).toList();
    require(readers.size() == 2, "expected the entry wrapper and reader");
    MethodNode wrapper = readers.stream().filter(LoadingTextReaderTest::hasLocalReaderCall).findFirst().orElseThrow();
    MethodNode implementation = readers.get(0) == wrapper ? readers.get(1) : readers.get(0);
    require(calls(wrapper, Opcodes.INVOKESTATIC, LOADING_UTILS, implementation.name, DESC).size() == 1,
        "entry does not call the reader");

    byte[] result = transform(transformer, input, "APPLIED");
    ClassNode patched = parse(result);
    MethodNode entry = methods(patched, wrapper.name, DESC).get(0);
    MethodNode delegate = methods(patched, implementation.name, DESC).get(0);
    require(calls(entry, Opcodes.INVOKESTATIC, LOADING_UTILS, delegate.name, DESC).size() == 1, "entry was replaced");
    require(calls(delegate, Opcodes.INVOKESTATIC, HOOKS, "readUtf8NormalizedWithoutBom", DESC).size() == 1,
        "implementation does not call the normalization hook");
    transform(transformer, result, "ALREADY_APPLIED");
    invokeEntry(result, wrapper.name);

    MethodNode duplicate = new MethodNode(implementation.access, "anotherReader", DESC, null, null);
    implementation.accept(duplicate);
    original.methods.add(duplicate);
    transform(transformer, write(original), "SKIPPED_STRUCTURAL");
    // A second BOM reader with the same signature but a different implementation is independent.
    calls(duplicate, Opcodes.INVOKEVIRTUAL, "java/lang/String", "replaceFirst",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;").get(0).name = "replaceAll";
    transform(transformer, write(original), "APPLIED");

    // Keep both the marker and hook call, but discard its result and return null.
    var hook = calls(delegate, Opcodes.INVOKESTATIC, HOOKS, "readUtf8NormalizedWithoutBom", DESC).get(0);
    delegate.instructions.insert(hook, new InsnNode(Opcodes.ACONST_NULL));
    delegate.instructions.insert(hook, new InsnNode(Opcodes.POP));
    transform(transformer, write(patched), "SKIPPED_STRUCTURAL");
  }

  private static boolean hasLocalReaderCall(MethodNode m) {
    for (var insn : m.instructions) {
      if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
          && call.owner.equals(LOADING_UTILS) && call.desc.equals(DESC))
        return true;
    }
    return false;
  }

  private static void invokeEntry(byte[] bytes, String name) throws Throwable {
    // The verified JVM rejects dotted names in unrelated methods of the original class.
    byte[] loadable = IllegalObfuscatedMemberNameRepair.repair(LOADING_UTILS, bytes);
    var type = new ClassLoader(LoadingTextReaderTest.class.getClassLoader()) {
      Class<?> define() {
        return defineClass(null, loadable, 0, loadable.length);
      }
    }.define();
    var read =
        MethodHandles.publicLookup().findStatic(type, name, MethodType.methodType(String.class, InputStream.class));
    var text = new ByteArrayInputStream("\ufeffA\r\n\u20ac\rB\ufeff".getBytes(StandardCharsets.UTF_8)) {
      boolean closed;

      @Override
      public void close() {
        closed = true;
      }
    };
    String output = (String) read.invokeExact((InputStream) text);
    require("A\n\u20acB\ufeff".equals(output), "incorrect wrapper normalization: " + output);
    require(text.closed, "entry did not close the input");
  }

  private static byte[] transform(PrepatcherTransformer transformer, byte[] bytes, String status) {
    System.clearProperty(STATUS);
    byte[] result = transformer.transform(null, LOADING_UTILS, null, null, bytes);
    require(status.equals(System.getProperty(STATUS)), "expected " + status + ", got " + System.getProperty(STATUS));
    require((result != null) == status.equals("APPLIED"), "unexpected output for " + status);
    return result;
  }

  private static ClassNode parse(byte[] bytes) {
    ClassNode node = new ClassNode();
    new ClassReader(bytes).accept(node, 0);
    return node;
  }

  private static byte[] write(ClassNode node) {
    ClassWriter writer = new ClassWriter(0);
    node.accept(writer);
    return writer.toByteArray();
  }

  private static void require(boolean ok, String message) {
    if (!ok) throw new AssertionError(message);
  }
}
