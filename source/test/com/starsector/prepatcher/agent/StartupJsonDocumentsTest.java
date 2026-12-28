package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.PrepatcherTransformer.LOADING_UTILS;
import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.startup.StartupDocumentScope.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.StarsectorPrepatcherDocuments;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.jar.JarFile;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;

/** Exercise the real parser and the lifetime of a load on both normal and exceptional exits. */
public final class StartupJsonDocumentsTest {
  private static final String HOOK = "com/fs/starfarer/api/StarsectorPrepatcherDocuments";
  private static final String SOURCE = "{ship:'example', slots:[{x:1,y:0.25},,null], active:true}";

  public static void main(String[] args) throws Throwable {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    System.setProperty("log4j.defaultInitOverride", "true");
    for (String file : args) check(file);
    System.out.println("OK startup document isolation, key order, parser errors, peers, lifetime and wiring");
  }

  private static void check(String file) throws Throwable {
    try (JarFile game = new JarFile(file)) {
      byte[] original = bytes(game, LOADING_UTILS);
      byte[] init = bytes(game, TARGET);
      var config = Files.createTempFile("startup-document-test", ".properties");
      try {
        Files.writeString(config, "patch.startupJsonDocuments=false\npatch.graphicsLibPerSpriteNormalCache=false\n");
        var off = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
        require(off.transform(null, LOADING_UTILS, null, null, original) == null, "disabled parser changed");
        require(off.transform(null, TARGET, null, null, init) == null, "disabled scope changed");
        Files.writeString(config, "patch.startupJsonDocuments=true\n");
        var on = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
        byte[] parser = apply(on, LOADING_UTILS, original, "APPLIED");
        byte[] loader = apply(on, TARGET, init, "APPLIED");
        apply(on, LOADING_UTILS, parser, "ALREADY_APPLIED");
        apply(on, TARGET, loader, "ALREADY_APPLIED");
        define(TARGET, loader).getDeclaredMethods();
        exercise(parser(original), parser(parser));
        scope(on, 3);
        for (int mask = 1; mask < 3; mask++) {
          Files.writeString(config, "patch.startupJsonDocuments=" + (mask == 1)
              + "\npatch.graphicsLibPerSpriteNormalCache=" + (mask == 2) + "\n");
          var subset = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
          scope(subset, mask);
          apply(subset, TARGET, loader, "SKIPPED_STRUCTURAL");
          byte[] subsetBytes = apply(subset, TARGET, init, "APPLIED");
          apply(subset, TARGET, subsetBytes, "ALREADY_APPLIED");
        }
        mutations(on, original, parser, loader);
        Files.writeString(config, "patch.loadingTextReader=true\npatch.startupLogAggregation=true\n");
        var all = new PrepatcherTransformer(PrepatcherConfig.load(config), null, null);
        byte[] combined = apply(all, LOADING_UTILS, original, "APPLIED");
        apply(all, LOADING_UTILS, combined, "ALREADY_APPLIED");
        exercise(parser(original), parser(combined));
      } finally {
        Files.deleteIfExists(config);
      }
    }
  }

  private static byte[] bytes(JarFile file, String name) throws Exception {
    try (InputStream in = file.getInputStream(file.getJarEntry(name + ".class"))) {
      return in.readAllBytes();
    }
  }

  private static byte[] apply(PrepatcherTransformer transformer, String name, byte[] input, String expected) {
    String status = "starsector.prepatcher.patchStatus." + name.replace('/', '.')
        + (name.equals(TARGET) ? ".startupScope" : ".startupJsonDocuments");
    System.clearProperty(status);
    byte[] result = transformer.transform(null, name, null, null, input);
    require(expected.equals(System.getProperty(status)),
        name + " expected " + expected + ", got " + System.getProperty(status));
    require((result != null) == expected.equals("APPLIED"), "unexpected output for " + expected);
    return result;
  }

  private static Class<?> define(String name, byte[] input) {
    byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(name, input);
    return new ClassLoader(StartupJsonDocumentsTest.class.getClassLoader()) {
      Class<?> load() {
        return defineClass(null, bytes, 0, bytes.length);
      }
    }.load();
  }

  private static MethodHandle parser(byte[] input) throws Exception {
    return MethodHandles.publicLookup().findStatic(define(LOADING_UTILS, input), "Ö00000",
        MethodType.methodType(JSONObject.class, String.class, String.class));
  }

  private static void exercise(MethodHandle vanilla, MethodHandle patched) throws Throwable {
    require(StarsectorPrepatcherDocuments.lookup(SOURCE) == null, "session leaked before load");
    patched.invoke("outside", SOURCE);
    require(StarsectorPrepatcherDocuments.lookup(SOURCE) == null, "parsed outside load");
    StarsectorPrepatcherDocuments.begin(1);
    try {
      StringJoiner collisions = new StringJoiner(",", "{", "}");
      for (int i = 0; i < 32; i++) {
        StringBuilder key = new StringBuilder();
        for (int bit = 1; bit < 32; bit *= 2) key.append((i & bit) == 0 ? "Aa" : "BB");
        collisions.add(key + ":" + i);
      }
      String[] inputs = {SOURCE, collisions.toString(), "{foo:(3;false;'ok'),empty:{},more:[]}",
          "{true:null, 0x10:4,'09':3, {a:1}:5, [3,4]:[,,]}", "{large:99999999999,small:-0.01}",
          "{a:\"#внутри\",# comment\r\nb: 'b',\ninner:{id:'x',tags:['a', 'b',]},}", "{[1e999]:7,x:1}",
          "{nested:{[-1e309]:2}}", "{a:1}", "{a:2}", "{v:'Aa'}", "{v:'BB'}"};
      for (String text : inputs) {
        JSONObject expected = (JSONObject) vanilla.invokeExact("original", text);
        JSONObject first = (JSONObject) patched.invokeExact("same", text);
        same(expected, first);
        first.put("modified", true);
        JSONObject second = (JSONObject) patched.invokeExact("another", new String(text));
        same(expected, second);
        same(expected, StarsectorPrepatcherDocuments.lookup(text));
      }
      var first = (JSONObject) patched.invokeExact("x", SOURCE);
      first.getJSONArray("slots").getJSONObject(0).put("x", 123);
      first.getJSONArray("slots").put(false);
      var expected = (JSONObject) vanilla.invokeExact("x", SOURCE);
      same(expected, (JSONObject) patched.invokeExact("x", SOURCE));
      for (String bad : new String[]{"{", "{a:1,a:2}", "{b: [", "{id:}"}) {
        for (String path : new String[]{"mod A", "mod B"}) {
          require(error(vanilla, path, bad).equals(error(patched, path, bad)), "changed parser error");
          require(StarsectorPrepatcherDocuments.lookup(bad) == null, "failed parse stored");
        }
      }
      var workers = Executors.newFixedThreadPool(4);
      try {
        var tasks = new ArrayList<Future<?>>();
        for (int i = 0; i < 100; i++) {
          tasks.add(workers.submit(() -> {
            JSONObject fresh = StarsectorPrepatcherDocuments.lookup(SOURCE);
            same(expected, fresh);
            fresh.getJSONArray("slots").getJSONObject(0).put("x", -1);
            return null;
          }));
        }
        for (var task : tasks) task.get();
      } finally {
        workers.shutdownNow();
      }
    } finally {
      StarsectorPrepatcherDocuments.end();
    }
    require(StarsectorPrepatcherDocuments.lookup(SOURCE) == null, "session retained after load");
  }

  private static String error(MethodHandle parser, String path, String source) throws Throwable {
    try {
      parser.invoke(path, source);
      throw new AssertionError("bad input accepted: " + source);
    } catch (JSONException expected) {
      return expected.getMessage();
    }
  }

  private static void same(Object a, Object b) throws JSONException {
    if (a instanceof JSONObject l && b instanceof JSONObject r) {
      require(l != r && l.length() == r.length(), "object not independent or different length");
      var right = r.keys();
      for (var it = l.keys(); it.hasNext();) {
        String key = (String) it.next();
        require(key.equals(right.next()), "changed key order");
        same(l.get(key), r.get(key));
      }
    } else if (a instanceof JSONArray l && b instanceof JSONArray r) {
      require(l != r && l.length() == r.length(), "array not independent or different length");
      for (int i = 0; i < l.length(); i++) same(l.opt(i), r.opt(i));
    } else {
      require((a == null) == (b == null) && Objects.equals(a, b), "different value or type");
    }
  }

  public static final class ResourceLoad {
    public void init(Map<?, ?> params) {
      initMain(params);
    }

    private void initMain(Map<?, ?> params) {
      initFileLoaders();
      initSpecStore(params);
      initMods();
    }

    private void initFileLoaders() {}
    private void initSpecStore(Map<?, ?> params) {
      params.size();
    }
    private void initMods() {}
  }

  private static void scope(PrepatcherTransformer transformer, int mask) throws Throwable {
    var sources = StarsectorPrepatcherDocuments.class.getDeclaredMethod("sources");
    sources.setAccessible(true);
    var node = new ClassNode();
    String fixture = ResourceLoad.class.getName().replace('.', '/');
    new ClassReader(fixture).accept(new ClassRemapper(node, new Remapper(ASM9) {
      @Override
      public String map(String name) {
        return fixture.equals(name) ? TARGET : name;
      }
    }), 0);
    node.nestHostClass = null;
    node.innerClasses.clear();
    byte[] bytes = apply(transformer, TARGET, writeClass(node), "APPLIED");
    for (byte[] state : new byte[][]{writeClass(node), bytes}) {
      escapedScope(transformer, state, Escape.REENTER);
      escapedScope(transformer, state, Escape.BRANCH);
      escapedScope(transformer, state, Escape.CATCH);
    }
    escapedScope(transformer, bytes, Escape.RETHROW);
    var changed = readClass(bytes);
    var main = methods(changed, "initMain", "(Ljava/util/Map;)V").get(0);
    var end = calls(main, INVOKESTATIC, HOOK, "end", "()V").get(0);
    var bypass = new LabelNode();
    main.instructions.insert(end, bypass);
    var boundary = main.tryCatchBlocks.get(0).end;
    main.instructions.insertBefore(boundary, new VarInsnNode(ALOAD, 1));
    main.instructions.insertBefore(boundary, new JumpInsnNode(IFNONNULL, bypass));
    rejectValid(transformer, changed);
    Class<?> type = define(TARGET, bytes);
    var init = MethodHandles.publicLookup().findVirtual(type, "init", MethodType.methodType(void.class, Map.class))
        .bindTo(type.getDeclaredConstructor().newInstance());
    for (boolean fail : new boolean[]{false, true}) {
      RuntimeException error = new RuntimeException("aborted load");
      Map<?, ?> input = new java.util.HashMap<>() {
        @Override
        public int size() {
          try {
            require(StarsectorPrepatcherDocuments.lookup(SOURCE) == null, "stale session");
            StarsectorPrepatcherDocuments.parse(SOURCE, SOURCE);
            require((StarsectorPrepatcherDocuments.lookup(SOURCE) != null) == ((mask & 1) != 0), "document flag");
            require((sources.invoke(null) != null) == ((mask & 2) != 0), "pixel flag");
            if ((mask & 2) != 0) {
              com.fs.starfarer.api.StarsectorPrepatcherTextureSources.decoded(new Object(),
                  java.nio.ByteBuffer.allocate(4), 1, 1, true);
            }
          } catch (JSONException | ReflectiveOperationException impossible) {
            throw new AssertionError(impossible);
          }
          if (fail) throw error;
          return 0;
        }
      };
      try {
        init.invokeExact(input);
        require(!fail, "exception swallowed");
      } catch (RuntimeException thrown) {
        require(thrown == error, "exception changed");
      }
      require(StarsectorPrepatcherDocuments.lookup(SOURCE) == null, "scope failed to detach");
      require(sources.invoke(null) == null, "source references leaked on scope exit");
    }
  }

  private static void rejectValid(PrepatcherTransformer transformer, ClassNode node) {
    var writer = new org.objectweb.asm.ClassWriter(org.objectweb.asm.ClassWriter.COMPUTE_FRAMES);
    node.accept(writer);
    byte[] valid = writer.toByteArray();
    define(node.name, valid).getDeclaredMethods();
    apply(transformer, node.name, valid, "SKIPPED_STRUCTURAL");
  }

  // An extra edge to the catch block or the final ATHROW can leave every hook intact.
  private static void jumpToHandler(PrepatcherTransformer transformer, ClassNode node, MethodNode method,
      AbstractInsnNode after, AbstractInsnNode target) {
    var bypass = new LabelNode();
    method.instructions.insertBefore(target, bypass);
    var jump = new InsnList();
    jump.add(new InsnNode(ACONST_NULL));
    jump.add(new VarInsnNode(ALOAD, 1));
    jump.add(new JumpInsnNode(IFNONNULL, bypass));
    jump.add(new InsnNode(POP));
    method.instructions.insert(after, jump);
    rejectValid(transformer, node);
  }

  private enum Escape { REENTER, BRANCH, CATCH, RETHROW }

  private static void escapedScope(PrepatcherTransformer transformer, byte[] input, Escape kind) {
    var node = readClass(input);
    var main = methods(node, "initMain", "(Ljava/util/Map;)V").get(0);
    var code = main.instructions;
    var specs = calls(main, INVOKEVIRTUAL, TARGET, "initSpecStore", null).get(0);
    var files = calls(main, INVOKEVIRTUAL, TARGET, "initFileLoaders", null).get(0);
    if (kind == Escape.RETHROW) {
      var cleanup = nextMeaningful(main.tryCatchBlocks.get(0).handler);
      jumpToHandler(transformer, node, main, specs, nextMeaningful(cleanup));
      return;
    }
    var escape = new LabelNode();
    if (kind == Escape.REENTER) {
      // A back edge to the original entry would execute begin() again after instrumentation.
      code.insert(files, escape);
      code.insert(specs, new JumpInsnNode(IFNULL, escape));
      code.insert(specs, new VarInsnNode(ALOAD, 1));
    } else {
      // A null cast is harmless on entry. A Map or a caught exception here throws
      // before initFileLoaders, outside the protected interval.
      code.insert(new InsnNode(POP));
      code.insert(new TypeInsnNode(CHECKCAST, "java/lang/String"));
      code.insert(escape);
      code.insert(new InsnNode(ACONST_NULL));
      if (kind == Escape.BRANCH) {
        var jump = new InsnList();
        jump.add(new VarInsnNode(ALOAD, 1));
        jump.add(new InsnNode(DUP));
        jump.add(new JumpInsnNode(IFNONNULL, escape));
        jump.add(new InsnNode(POP));
        code.insert(specs, jump);
      } else {
        var from = new LabelNode();
        var to = new LabelNode();
        code.insertBefore(specs, from);
        code.insert(specs, to);
        main.tryCatchBlocks.add(0, new TryCatchBlockNode(from, to, escape, "java/lang/Exception"));
      }
    }
    rejectValid(transformer, node);
  }

  private static void mutations(PrepatcherTransformer on, byte[] original, byte[] parser, byte[] loader) {
    // A detour beyond the error handler can substitute a path even though every
    // instruction between buffer creation and parsing passes the local checks.
    for (byte[] state : new byte[][]{original, parser}) {
      var node = readClass(state);
      var body = methods(node, "Ö00000", "(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONObject;").get(0);
      var init = calls(body, INVOKESPECIAL, "java/lang/StringBuffer", "<init>", "()V").get(0);
      var store = nextMeaningful(init);
      var back = new LabelNode();
      var tail = new LabelNode();
      var code = body.instructions;
      code.insert(store, back);
      code.insert(store, new JumpInsnNode(GOTO, tail));
      code.add(tail);
      code.add(new VarInsnNode(ALOAD, 0));
      code.add(new VarInsnNode(ASTORE, 1));
      code.add(new JumpInsnNode(GOTO, back));
      rejectValid(on, node);
    }
    var patched = readClass(parser);
    var normalizer = methods(patched, "Ö00000", "(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONObject;").get(0);
    var buffer = calls(normalizer, INVOKESPECIAL, "java/lang/StringBuffer", "<init>", "()V").get(0);
    jumpToHandler(on, patched, normalizer, nextMeaningful(buffer),
        nextMeaningful(normalizer.tryCatchBlocks.get(0).handler));
    var altered = readClass(original);
    MethodNode method =
        methods(altered, "Ö00000", "(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONObject;").get(0);
    var read = calls(method, INVOKEVIRTUAL, "java/lang/String", "charAt", "(I)C").get(0);
    ((VarInsnNode) previousMeaningful(previousMeaningful(read))).var = 0;
    apply(on, LOADING_UTILS, writeClass(altered), "SKIPPED_STRUCTURAL");
    // A legal frame can refer to the uninitialized JSONObject by the offset of its NEW.
    var framed = readClassExpanded(original);
    var body = methods(framed, "Ö00000", method.desc).get(0);
    var allocation = meaningfulInstructions(body).stream()
        .filter(n -> n instanceof TypeInsnNode t && t.getOpcode() == NEW && t.desc.equals("org/json/JSONObject"))
        .findFirst().orElseThrow();
    var constructor = calls(body, INVOKESPECIAL, "org/json/JSONObject", "<init>", "(Ljava/lang/String;)V").get(0);
    var label = new LabelNode();
    body.instructions.insertBefore(allocation, label);
    var debug = new LabelNode();
    body.instructions.insertBefore(constructor, debug);
    body.instructions.insertBefore(constructor, new LineNumberNode(123, debug));
    byte[] annotated = apply(on, LOADING_UTILS, writeClass(framed), "APPLIED");
    define(LOADING_UTILS, annotated).getDeclaredMethods();
    body.instructions.insertBefore(constructor,
        new FrameNode(F_NEW, 3, new Object[]{"java/lang/String", "java/lang/String", "java/lang/StringBuffer"}, 3,
            new Object[]{label, label, "java/lang/String"}));
    byte[] valid = writeClass(framed);
    define(LOADING_UTILS, valid).getDeclaredMethods();
    apply(on, LOADING_UTILS, valid, "SKIPPED_STRUCTURAL");

    var wired = readClass(parser);
    MethodNode parse = methods(wired, "Ö00000", method.desc).get(0);
    var branch = (JumpInsnNode) nextMeaningful(nextMeaningful(calls(parse, INVOKESTATIC, HOOK, "lookup", null).get(0)));
    branch.setOpcode(IFNONNULL);
    apply(on, LOADING_UTILS, writeClass(wired), "SKIPPED_STRUCTURAL");
    branch.setOpcode(IFNULL);
    var helper = calls(parse, INVOKESTATIC, HOOK, "parse", null).get(0);
    helper.itf = true;
    apply(on, LOADING_UTILS, writeClass(wired), "SKIPPED_STRUCTURAL");
    helper.itf = false;
    var miss = previousFrame(nextMeaningful(branch.label));
    miss.stack.set(0, "java/lang/String");
    apply(on, LOADING_UTILS, writeClass(wired), "SKIPPED_STRUCTURAL");
    var scoped = readClass(loader);
    MethodNode init = methods(scoped, "init", "(Ljava/util/Map;)V").get(0);
    init.tryCatchBlocks.get(init.tryCatchBlocks.size() - 1).type = "java/lang/Exception";
    apply(on, TARGET, writeClass(scoped), "SKIPPED_STRUCTURAL");
    var handler = init.tryCatchBlocks.get(init.tryCatchBlocks.size() - 1);
    handler.type = null;
    var cleanup = previousFrame(nextMeaningful(handler.handler));
    init.instructions.remove(cleanup);
    apply(on, TARGET, writeClass(scoped), "SKIPPED_STRUCTURAL");
  }

  private static FrameNode previousFrame(AbstractInsnNode insn) {
    for (var n = insn.getPrevious(); n != null && n.getOpcode() < 0; n = n.getPrevious())
      if (n instanceof FrameNode frame) return frame;
    throw new AssertionError("missing generated frame");
  }

  private static void require(boolean value, String failure) {
    if (!value) throw new AssertionError(failure);
  }
}
