package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.H;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Names.HOOKS;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.MapRenderListChecks;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class MapRenderEntityListTest {
  private static final String STATUS = "starsector.prepatcher.patchStatus." + H.replace('/', '.') + ".";
  private static final String BORROW = "borrowRenderEntityList";
  private static final String DESC = "(Ljava/util/Collection;)Ljava/util/List;";
  private static final List<String> OTHERS = List.of("labelSpatialCandidates", "intelEntityIndex",
      "systemNebulaCache", "sampleCacheClearThrottle", "gridLineCap");

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    MapRenderListChecks.run(config(true), config(false));
    for (String path : args) {
      Path core = Path.of(path).toAbsolutePath().getParent();
      var ns = GameNamespace.from(RoleBindings.discover(core));
      String target = ns.nativeName(H);
      try (var jar = new JarFile(path)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(target + ".class")).readAllBytes();
        byte[] input = ns.toCanonical(raw);
        byte[] output = apply(input, "APPLIED", "APPLIED");
        var render = render(readClass(output));
        check(countCalls(render, INVOKESTATIC, HOOKS, BORROW, DESC) == 1, "List descriptor");
        check(countCalls(render, INVOKESTATIC, HOOKS, "borrowEntityList", null) == 0, "legacy borrow");
        byte[] nativeBytes = ns.toNative(output);
        verifyClass(nativeBytes);
        verifyJvm(core, target, nativeBytes);
        apply(ns.toCanonical(nativeBytes), "ALREADY_APPLIED", "ALREADY_APPLIED");

        // The group also composes when the other five patches already own their regions.
        byte[] earlier = apply(input, null, "APPLIED");
        check(countCalls(render(readClass(earlier)), INVOKESTATIC, HOOKS, BORROW, null) == 0, "disabled");
        byte[] later = apply(earlier, "APPLIED", "ALREADY_APPLIED");
        apply(later, "ALREADY_APPLIED", "ALREADY_APPLIED");
        damage(earlier, output);
        System.out.println("OK map render entity list " + path);
      }
    }
  }

  private static PrepatcherConfig config(boolean enabled) throws Exception {
    var constructor = PrepatcherConfig.class.getDeclaredConstructor(Properties.class);
    constructor.setAccessible(true);
    var properties = new Properties();
    properties.setProperty("patch.mapRenderStuff", Boolean.toString(enabled));
    properties.setProperty("scratch.trim.maxListCapacity", "2048");
    properties.setProperty("scratch.trimGraceMs", "100");
    return constructor.newInstance(properties);
  }

  private static byte[] apply(byte[] input, String expected, String others) throws Exception {
    System.clearProperty(STATUS + "mapRenderStuff");
    for (String id : OTHERS) System.clearProperty(STATUS + id);
    var transformer = new PrepatcherTransformer(config(expected != null), null, null);
    byte[] result = transformer.transform(null, H, null, null, input);
    check(java.util.Objects.equals(expected, System.getProperty(STATUS + "mapRenderStuff")), "expected " + expected);
    for (String id : OTHERS) check(others.equals(System.getProperty(STATUS + id)), id);
    check((result != null) == ("APPLIED".equals(expected) || "APPLIED".equals(others)), "unexpected rewrite");
    return result;
  }

  private static MethodNode render(ClassNode node) {
    return requireMethod(node, "renderStuff", "(FZ)V");
  }

  private static void reject(byte[] bytes, Consumer<MethodNode> edit) throws Exception {
    var node = readClassExpanded(bytes);
    edit.accept(render(node));
    apply(writeClass(node), "SKIPPED_STRUCTURAL", "ALREADY_APPLIED");
  }

  private static void damage(byte[] earlier, byte[] output) throws Exception {
    for (byte[] bytes : List.of(earlier, output)) {
      boolean patched = bytes == output;
      var render = render(readClassExpanded(bytes));
      var retain = patched ? only(calls(render, INVOKESTATIC, HOOKS, "retainAllFast", null), "retain hook")
          : only(calls(render, INVOKEINTERFACE, "java/util/Set", "retainAll", null), "retainAll");
      int local = ((VarInsnNode) previousMeaningful(patched ? previousMeaningful(retain) : retain)).var;
      for (boolean aliasIterator : List.of(false, true)) reject(bytes, m -> {
        var iterator = calls(m, INVOKEINTERFACE, "java/util/List", "iterator", "()Ljava/util/Iterator;").stream()
            .filter(c -> previousMeaningful(c) instanceof VarInsnNode v && v.var == local).findFirst().orElseThrow();
        var escape = new InsnList();
        escape.add(new InsnNode(DUP));
        escape.add(new VarInsnNode(ASTORE, m.maxLocals++));
        if (aliasIterator) m.instructions.insert(iterator, escape);
        else m.instructions.insertBefore(iterator, escape);
      });
      reject(bytes, m -> {
        var extra = new InsnList();
        extra.add(new MethodInsnNode(INVOKESTATIC, "java/util/Collections", "emptySet", "()Ljava/util/Set;", false));
        extra.add(new VarInsnNode(ALOAD, local));
        extra.add(new MethodInsnNode(INVOKEINTERFACE, "java/util/Set", "removeAll", "(Ljava/util/Collection;)Z", true));
        extra.add(new InsnNode(POP));
        var call = m.instructions.get(render.instructions.indexOf(retain));
        m.instructions.insert(nextMeaningful(call), extra);
      });
      reject(bytes, m -> {
        for (var insn : m.instructions) {
          if (insn instanceof FrameNode f && f.local.size() > local && "java/util/List".equals(f.local.get(local))) {
            f.local.set(local, "java/util/ArrayList");
            return;
          }
        }
        throw new AssertionError("missing List stack map");
      });
    }
    reject(output, m -> only(calls(m, INVOKESTATIC, HOOKS, BORROW, DESC), BORROW).desc =
        "(Ljava/util/Collection;)Ljava/util/ArrayList;");
    reject(output, m -> only(calls(m, INVOKESTATIC, HOOKS, BORROW, DESC), BORROW).name = "borrowEntityList");
  }

  // Resolve each native hierarchy independently. Never initialize the map UI.
  private static void verifyJvm(Path core, String target, byte[] output) throws Exception {
    URL[] urls = {core.resolve("starfarer_obf.jar").toUri().toURL(), core.resolve("starfarer.api.jar").toUri().toURL(),
        core.resolve("fs.common_obf.jar").toUri().toURL(), core.resolve("fs.sound_obf.jar").toUri().toURL()};
    try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
      @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        if (!name.startsWith("com.fs.")) return getSystemClassLoader().loadClass(name);
        String owner = name.replace('.', '/');
        try (var in = getResourceAsStream(owner + ".class")) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(owner, owner.equals(target) ? output : in.readAllBytes());
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    }) {
      loader.loadClass(target.replace('/', '.')).getDeclaredMethods();
    }
  }

  private static void check(boolean ok, String detail) {
    if (!ok) throw new AssertionError(detail);
  }
}
