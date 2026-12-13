package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.TooltipDistanceCull.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.starsector.prepatcher.agent.campaign.TooltipDistanceCull;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.io.*;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceMethodVisitor;

public final class TooltipDistanceCullTest {
  private static final String ID = "tooltipDistanceCull";
  private static final String FS = "com/fs/starfarer/";
  private static final String ENTITY = FS + "campaign/CampaignEntity";
  private static final String UTILS = FS + "prototype/Utils";
  private static final String V = "org/lwjgl/util/vector/Vector2f";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Exception {
    if (args.length == 0) throw new IllegalArgumentException("Expected starfarer_obf.jar path(s)");
    for (String path : args) {
      Path core = Path.of(path).toAbsolutePath().getParent();
      try (var jar = new JarFile(path)) {
        byte[] raw = jar.getInputStream(jar.getJarEntry(TARGET + ".class")).readAllBytes();
        byte[] utils = jar.getInputStream(jar.getJarEntry(UTILS + ".class")).readAllBytes();
        var ns = GameNamespace.from(RoleBindings.discover(core));
        byte[] direct = apply(raw, "APPLIED");
        apply(direct, "ALREADY_APPLIED");
        byte[] input = ns.toCanonical(raw);
        byte[] patched = apply(input, "APPLIED");
        byte[] output = ns.toNative(patched);
        apply(ns.toCanonical(output), "ALREADY_APPLIED");
        verifyClass(output);
        sameMethods(readClassExpanded(direct), readClassExpanded(output));
        roundTrip(raw, output);
        damage(input, patched);
        verifyJvm(core, output);
        var fixture = new Fixture(raw, output, utils);
        fixture.cases();
        System.out.println("OK tooltip distance cull " + path + " (" + fixture.checked + " differential cases)");
      }
    }
  }

  private static byte[] apply(byte[] input, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(TARGET, input,
        PresentationStructuralContract.inspect(TARGET, input, CONFIG));
    String status = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + "." + ID;
    System.clearProperty(status);
    envelope.apply(state, ID, true, new TooltipDistanceCull());
    if (!envelope.validateFinalComposition(state)) throw new AssertionError("composition");
    envelope.finalizeAppliedPatches(state);
    if (!expected.equals(System.getProperty(status)) || expected.equals("APPLIED") != state.changed
        || (!state.changed && state.bytes != input)) throw new AssertionError("expected " + expected);
    return state.bytes;
  }

  // Resolve each native game hierarchy separately, without initializing the UI.
  private static void verifyJvm(Path core, byte[] output) throws Exception {
    URL[] urls = {core.resolve("starfarer_obf.jar").toUri().toURL(), core.resolve("starfarer.api.jar").toUri().toURL(),
        core.resolve("fs.common_obf.jar").toUri().toURL(), core.resolve("fs.sound_obf.jar").toUri().toURL()};
    try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
      @Override
      protected Class<?> findClass(String name) throws ClassNotFoundException {
        String owner = name.replace('.', '/');
        if (!owner.startsWith("com/fs/")) return ClassLoader.getSystemClassLoader().loadClass(name);
        try (var in = getResourceAsStream(owner + ".class")) {
          if (in == null) throw new ClassNotFoundException(name);
          byte[] bytes = IllegalObfuscatedMemberNameRepair.repair(owner, owner.equals(TARGET) ? output : in.readAllBytes());
          return defineClass(name, bytes, 0, bytes.length);
        } catch (IOException e) {
          throw new ClassNotFoundException(name, e);
        }
      }
    }) {
      loader.loadClass(TARGET.replace('/', '.')).getDeclaredMethods();
    }
  }

  private static MethodNode update(ClassNode node) {
    return only(node.methods.stream().filter(m -> m.name.equals("o00000") && m.desc.startsWith("(FL")
        && m.desc.endsWith(";)V")).toList(), "update");
  }

  private static String body(MethodNode method) {
    var text = new Textifier();
    method.accept(new TraceMethodVisitor(text));
    var out = new StringWriter();
    text.print(new PrintWriter(out));
    return out.toString();
  }

  private static void sameMethods(ClassNode a, ClassNode b) {
    if (a.methods.size() != b.methods.size()) throw new AssertionError("method count");
    for (var m : a.methods) {
      var other = requireMethod(b, m.name, m.desc);
      if (m.access != other.access || !body(m).equals(body(other))) throw new AssertionError(m.name + m.desc);
    }
  }

  // Undo the move and eight-opcode guard on a copy. Compare all code, edges and expanded frames.
  private static void roundTrip(byte[] raw, byte[] output) {
    var original = readClassExpanded(raw);
    var candidate = readClassExpanded(output);
    var m = update(candidate);
    var ops = meaningfulInstructions(m);
    var visible = only(calls(m, INVOKEINTERFACE, ENTITY, "isVisibleToPlayerFleet", "()Z"), "visibility");
    int filter = ops.indexOf(visible) - 1;
    var before = meaningfulInstructions(update(original));
    int start = before.indexOf(only(calls(update(original), INVOKEINTERFACE, ENTITY, "isVisibleToPlayerFleet",
        "()Z"), "original visibility")) - 1;
    var distance = only(calls(update(original), INVOKESTATIC, UTILS, "return", "(L" + V + ";L" + V + ";)F"),
        "original distance");
    var geometry = ops.get(before.indexOf(nextMeaningful(nextMeaningful(distance))) + 8);
    var moved = new InsnList();
    for (var n = ops.get(start); n != ops.get(filter - 8); ) {
      var next = n.getNext();
      m.instructions.remove(n);
      moved.add(n);
      n = next;
    }
    ops.subList(filter - 8, filter).forEach(m.instructions::remove);
    int frames = 0;
    for (var n = ops.get(filter); n != geometry; n = n.getNext()) {
      if (n instanceof FrameNode f) {
        if (!f.local.subList(13, 15).equals(List.of(FLOAT, FLOAT))) throw new AssertionError("filter locals");
        f.local.subList(13, 15).clear();
        frames++;
      }
    }
    if (frames != 4) throw new AssertionError("filter frames");
    m.instructions.insertBefore(geometry, moved);
    sameMethods(original, candidate);
  }

  private static void reject(byte[] bytes, Consumer<MethodNode> edit) {
    var node = readClass(bytes);
    edit.accept(update(node));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
  }

  private static List<LdcInsnNode> caps(MethodNode m) {
    return meaningfulInstructions(m).stream().filter(n -> n instanceof LdcInsnNode c && c.cst.equals(150f))
        .map(LdcInsnNode.class::cast).toList();
  }

  private static void damage(byte[] input, byte[] patched) {
    var earlier = readClass(input);
    update(earlier).instructions.insert(new InsnNode(NOP));
    byte[] composed = apply(writeClass(earlier), "APPLIED");
    if (firstExecutable(update(readClass(composed))).getOpcode() != NOP)
      throw new AssertionError("earlier update edit lost");
    apply(composed, "ALREADY_APPLIED");

    var node = readClass(input);
    addPatchMarker(node, ID);
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node = readClass(patched);
    node.fields.remove(uniqueField(node, PATCH_MARKER_PREFIX + ID));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    node = readClass(input);
    node.methods.add(new MethodNode(ACC_PUBLIC, "o00000", "(FLother/Input;)V", null, null));
    apply(writeClass(node), "SKIPPED_STRUCTURAL");
    reject(input, m -> m.desc = "(FLother/Input;)V");
    reject(input, m -> m.desc = "(F[Ljava/lang/Object;)V");
    reject(input, m -> m.access |= ACC_STATIC);
    for (byte[] bytes : List.of(input, patched)) {
      int count = bytes == input ? 2 : 3;
      for (int i = 0; i < count; i++) {
        int index = i;
        reject(bytes, m -> caps(m).get(index).cst = 149f);
      }
      reject(bytes, m -> calls(m, INVOKEINTERFACE, ENTITY, "getRadius", "()F").get(0).name = "getSize");
      reject(bytes, m -> calls(m, INVOKESTATIC, UTILS, "return", "(L" + V + ";L" + V + ";)F").get(0).name = "other");
      reject(bytes, m -> {
        var scale = meaningfulInstructions(m).stream().filter(n -> n instanceof LdcInsnNode c && c.cst.equals(.67f))
            .findFirst().orElseThrow();
        m.instructions.set(scale, new LdcInsnNode(.66f));
      });
      reject(bytes, m -> ((LdcInsnNode) previousMeaningful(calls(m, INVOKEINTERFACE, ENTITY, "hasTag", null)
          .get(0))).cst = "other");
      reject(bytes, m -> {
        var cmp = meaningfulInstructions(m).stream().filter(n -> n.getOpcode() == FCMPG).findFirst().orElseThrow();
        m.instructions.set(cmp, new InsnNode(FCMPL));
      });
      reject(bytes, m -> {
        var edges = meaningfulInstructions(m).stream().filter(n -> n.getOpcode() == IFGE)
            .map(JumpInsnNode.class::cast).toList();
        edges.get(0).label = edges.get(bytes == input ? 3 : 1).label;
      });
      reject(bytes, m -> {
        var pass = (JumpInsnNode) nextMeaningful(calls(m, INVOKEINTERFACE, ENTITY, "isVisibleToPlayerFleet", null).get(0));
        m.instructions.insert(new JumpInsnNode(GOTO, pass.label));
      });
    }
    reject(patched, m -> {
      var pass = (JumpInsnNode) nextMeaningful(calls(m, INVOKEINTERFACE, ENTITY, "isVisibleToPlayerFleet", null).get(0));
      ((FrameNode) pass.label.getNext()).local.set(0, INTEGER);
    });
  }

  public static class Vec {
    public float x, y;
    Vec(float x) { this.x = x; }
  }

  public interface Entity {
    boolean isVisibleToPlayerFleet();
    boolean isHidden();
    boolean hasTag(String tag);
    Vec getLocation();
    float getRadius();
  }

  public interface Jump {}

  private static final StringBuilder trace = new StringBuilder();
  private static final Obj PLAYER = new Obj(0, 100);
  private static final TooltipDistanceCullTest ENGINE = new TooltipDistanceCullTest();

  public static TooltipDistanceCullTest getInstance() { trace.append("engine "); return ENGINE; }
  public Obj getPlayerFleet() { trace.append("player "); return PLAYER; }

  public static class Obj implements Entity {
    int id, flags, reads;
    final Vec location;
    final float[] radii;

    Obj(float distance, float... radii) {
      this.location = new Vec(distance);
      this.radii = radii;
    }

    private void event(String name) { trace.append(id).append(name).append(' '); }
    public boolean isVisibleToPlayerFleet() { event("visible"); return (flags & 1) == 0; }
    public boolean isHidden() { event("hidden"); return (flags & 2) != 0; }
    public boolean hasTag(String tag) { event(tag); return (flags & (tag.equals("debris") ? 4 : 8)) != 0; }
    public Vec getLocation() { event("loc"); return location; }
    public float getRadius() { event("radius"); return radii[reads++ % radii.length]; }
  }

  private static final class Point extends Obj implements Jump {
    Point(float distance, float... radii) { super(distance, radii); }
  }

  // Supply just cursor, zoom and list. Keep the actual loop, distance helper and stack maps.
  private static MethodNode wrapper(byte[] bytes, String name) {
    var m = update(readClassExpanded(bytes));
    var out = new MethodNode(ACC_PUBLIC | ACC_STATIC, name, "(L" + V + ";FLjava/util/List;)L" + ENTITY + ";",
        null, null);
    out.visitVarInsn(ALOAD, 0); out.visitVarInsn(ASTORE, 4);
    out.visitVarInsn(FLOAD, 1); out.visitVarInsn(FSTORE, 6);
    out.visitVarInsn(ALOAD, 2); out.visitVarInsn(ASTORE, 7);
    var store = nextMeaningful(only(calls(m, INVOKEVIRTUAL, null, "getList", null), "list"));
    for (var n = store.getNext(); n.getOpcode() != IFNONNULL; ) {
      var next = n.getNext();
      if (n instanceof FrameNode f) for (int i : new int[]{0, 1, 2, 3, 5}) f.local.set(i, TOP);
      m.instructions.remove(n);
      out.instructions.add(n);
      n = next;
    }
    out.visitInsn(ARETURN);
    return out;
  }

  private static final class Fixture extends ClassLoader {
    private final Method vanilla, candidate;
    private int checked;

    Fixture(byte[] before, byte[] after, byte[] utils) throws Exception {
      String fixture = "tooltip/ScanFixture";
      Map<String, String> types = Map.of(TARGET, fixture, UTILS, fixture,
          ENTITY, Type.getInternalName(Entity.class), V, Type.getInternalName(Vec.class),
          FS + "campaign/fleet/CampaignFleet", Type.getInternalName(Obj.class),
          FS + "campaign/CampaignEngine", Type.getInternalName(TooltipDistanceCullTest.class),
          FS + "api/campaign/JumpPointAPI", Type.getInternalName(Jump.class));
      var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
      var cv = new ClassRemapper(writer, new Remapper(ASM9) {
        @Override public String map(String n) { return types.getOrDefault(n, n); }
      });
      cv.visit(V17, ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
      wrapper(before, "original").accept(cv);
      wrapper(after, "candidate").accept(cv);
      requireMethod(readClassExpanded(utils), "return", "(L" + V + ";L" + V + ";)F").accept(cv);
      cv.visitEnd();
      byte[] code = writer.toByteArray();
      var type = defineClass(null, code, 0, code.length);
      vanilla = type.getMethod("original", Vec.class, float.class, List.class);
      candidate = type.getMethod("candidate", Vec.class, float.class, List.class);
    }

    private Obj run(Method fn, List<Obj> list, float view) throws Exception {
      trace.setLength(0);
      for (int i = 0; i < list.size(); i++) {
        list.get(i).reads = 0;
        list.get(i).id = i;
      }
      return (Obj) fn.invoke(null, new Vec(0), view, list);
    }

    private Obj compare(List<Obj> list, float view) throws Exception {
      Obj winner = run(vanilla, list, view);
      // Predict the new order independently, retaining vanilla's in-range radius reads.
      var expected = new StringBuilder();
      for (Obj o : list) {
        expected.append("engine player ");
        if (o == PLAYER) continue;
        expected.append(o.id).append("loc ");
        float x = 0f - o.location.x, y = 0f - o.location.y;
        float distance = (float) Math.sqrt(x * x + y * y);
        if (!(distance < 150f * view * (o instanceof Jump ? .67f : 1f))) continue;
        expected.append(o.id).append("visible ");
        if ((o.flags & 1) != 0) continue;
        expected.append(o.id).append("hidden ");
        if ((o.flags & 2) != 0) continue;
        expected.append(o.id).append("debris ");
        if ((o.flags & 4) != 0) continue;
        expected.append(o.id).append("no_entity_tooltip ");
        if ((o.flags & 8) != 0) continue;
        for (int j = 0; j < o.reads; j++) expected.append(o.id).append("radius ");
      }
      Obj actual = run(candidate, list, view);
      if (winner != actual || !trace.toString().contentEquals(expected))
        throw new AssertionError("case " + checked + " vanilla " + winner + " candidate " + actual
            + " expected " + expected + " actual " + trace);
      checked++;
      return actual;
    }

    private void expect(Obj winner, float view, Obj... objects) throws Exception {
      if (compare(List.of(objects), view) != winner) throw new AssertionError("unexpected winner");
    }

    void cases() throws Exception {
      expect(null, 1);
      expect(null, 1, PLAYER);
      Obj big = new Obj(1, 100), small = new Obj(5, 6), twin = new Obj(1, 100);
      Obj closer = new Obj(.5f, 200), smallerTie = new Obj(1, 5);
      expect(closer, 1, big, closer); // Only the first branch can select closer.
      expect(small, 1, big, small);   // Only the second branch can select small.
      expect(big, 1, big, twin);
      expect(twin, 1, twin, big);
      expect(big, 1, small, big);
      expect(smallerTie, 1, big, smallerTie);
      expect(null, 1, new Obj(10, 10));
      expect(null, Float.NaN, big);
      expect(null, 1, new Obj(Float.NaN, 100), new Obj(1, Float.NaN));
      expect(null, 1, new Point(67, 100));
      expect(small, 1, PLAYER, big, new Point(155, 400), small, new Obj(150, 999));
      compare(List.of(PLAYER, new Obj(1, 10, 9, 12, 8), new Point(4, 8, 7, 30, 25), new Obj(500, 1000)), 1);

      for (boolean jump : new boolean[]{false, true}) {
        for (float view : new float[]{1, .01f, .3f, .67f, 1.001f, 1.9f, 3.75f, 9.999f}) {
          float cap = 150f * view * (jump ? .67f : 1f);
          for (float d : new float[]{0, Math.nextDown(cap), cap, Math.nextUp(cap), Float.NaN, Float.POSITIVE_INFINITY}) {
            for (int flags = 0; flags < 16; flags++) {
              Obj o = jump ? new Point(d, 10000) : new Obj(d, 10000);
              o.flags = flags;
              expect(d < cap && flags == 0 ? o : null, view, o);
            }
          }
        }
      }
      float[] special = {0, -0f, 1, -1, .67f, Float.MIN_VALUE, Float.MAX_VALUE, Float.POSITIVE_INFINITY,
          Float.NEGATIVE_INFINITY, Float.NaN, 100.5f, 150f};
      for (float view : special) for (float d : special) for (float radius : special)
        compare(List.of(new Obj(d, radius), new Point(d, radius), PLAYER, big, small), view);
      Random rnd = new Random(44);
      for (int i = 0; i < 5000; i++) {
        List<Obj> objects = new ArrayList<>();
        for (int j = 0; j < i % 14; j++) {
          float d = rnd.nextBoolean() ? rnd.nextFloat() * 200 : special[rnd.nextInt(special.length)];
          float[] r = {rnd.nextFloat() * 220, special[rnd.nextInt(special.length)], rnd.nextFloat() * 250, 70};
          Obj o = rnd.nextBoolean() ? new Point(d, r) : new Obj(d, r);
          o.flags = rnd.nextInt(5) == 0 ? rnd.nextInt(16) : 0;
          o.location.y = rnd.nextFloat() * 45;
          objects.add(o);
        }
        compare(objects, i % 2 == 0 ? 1 : special[i % special.length]);
      }
    }
  }
}
