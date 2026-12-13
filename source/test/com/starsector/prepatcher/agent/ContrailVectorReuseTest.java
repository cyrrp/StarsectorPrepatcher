package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.campaign.ContrailVectorReuse.TARGET;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.campaign.fleet.ContrailEngineV2;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2.Contrail;
import com.fs.starfarer.campaign.fleet.ContrailEngineV2.ContrailPoint;
import com.fs.starfarer.loading.specs.EngineSlot.BlendMode;
import com.starsector.prepatcher.agent.campaign.ContrailVectorReuse;
import com.starsector.prepatcher.agent.patch.StructuralMismatchException;
import java.awt.Color;
import java.io.*;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.Consumer;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;

/** Run once per native RC10 classpath. No graphics context or campaign is needed. */
public final class ContrailVectorReuseTest {
  private static final String SELF = Type.getInternalName(ContrailVectorReuseTest.class);
  private static final String V = Type.getInternalName(Vector2f.class);
  private static final String ID = "contrailVectorReuse";
  private static final ClassLoader LOADER = ContrailVectorReuseTest.class.getClassLoader();

  public static void main(String[] args) throws Throwable {
    byte[] raw = resource(TARGET);
    check(pipeline(false).transform(LOADER, TARGET, null, null, raw) == null, "kill switch");
    byte[] result = apply(raw, "APPLIED");
    apply(result, "ALREADY_APPLIED");
    var direct = new PrepatcherTransformer(config(true), LOADER);
    check(Arrays.equals(direct.transform(LOADER, TARGET, null, null, raw), result),
        "namespace or presentation changed native output");
    verifyClass(result);
    VerifiedGameLoader.verify(TARGET, result);
    damage(raw, result);
    var original = renderer(raw);
    var optimized = renderer(result);
    for (int seed = 0; seed < 350; seed++) {
      var a = scene(seed);
      var b = scene(seed);
      for (float alpha : new float[]{1, 0, .375f, 1}) {
        int[] before = render(original, a, alpha, seed % 7 == 0);
        int[] after = render(optimized, b, alpha, seed % 7 == 0);
        check(Arrays.equals(before, after), "seed " + seed + " mismatch at " + Arrays.mismatch(before, after));
      }
    }
    check(recursions > 0, "nested render never ran");
    System.out.println("Contrail vector reuse passed 1400 paired renders including nested draws");
  }

  private static byte[] resource(String name) throws IOException {
    try (var in = LOADER.getResourceAsStream(name + ".class")) { return in.readAllBytes(); }
  }

  private static PrepatcherConfig config(boolean enabled) throws Exception {
    var settings = new Properties();
    settings.setProperty("patch." + ID, Boolean.toString(enabled));
    settings.setProperty("patch.fastForwardPresentation", "true");
    var ctor = PrepatcherConfig.class.getDeclaredConstructor(Properties.class);
    ctor.setAccessible(true);
    return ctor.newInstance(settings);
  }

  private static OrderedTransformerPipeline pipeline(boolean enabled) throws Exception {
    var config = config(enabled);
    return PrepatcherAgent.createOrderedPipeline(config, new PrepatcherTransformer(config, LOADER), LOADER,
        null, false, false, false, false, false, false);
  }

  private static byte[] apply(byte[] input, String expected) throws Exception {
    String key = "starsector.prepatcher.patchStatus." + TARGET.replace('/', '.') + ".";
    System.clearProperty(key + ID);
    System.clearProperty(key + "composition");
    byte[] output = pipeline(true).transform(LOADER, TARGET, null, null, input);
    String status = System.getProperty(key + ID);
    check(expected.equals(status), "expected " + expected + ", got " + status);
    check("PASSED".equals(System.getProperty(key + "composition")), "composition");
    check((output != null) == expected.equals("APPLIED"), "atomic apply");
    return output;
  }

  private static MethodNode method(ClassNode n) { return requireMethod(n, "render", "(F)V"); }

  private static MethodInsnNode intersection(MethodNode m) {
    return calls(m, INVOKESTATIC, null, null, null).stream()
        .filter(c -> c.owner.startsWith("com/fs/util/")).findFirst().orElseThrow();
  }

  private static void damage(byte[] input, byte[] output) throws Exception {
    for (byte[] bytes : List.of(input, output)) {
      reject(bytes, m -> calls(m, INVOKESTATIC, V, "add", null).get(1).name = "sub");
      reject(bytes, m -> intersection(m).name += "Changed");
      reject(bytes, m -> {
        var call = intersection(m);
        var last = (VarInsnNode) previousMeaningful(call);
        last.var = ((VarInsnNode) previousMeaningful(last)).var;
      });
      reject(bytes, m -> {
        var last = (VarInsnNode) previousMeaningful(intersection(m));
        var after = nextMeaningful(nextMeaningful(nextMeaningful(intersection(m))));
        m.instructions.insert(after, new InsnNode(POP));
        m.instructions.insert(after, new VarInsnNode(ALOAD, last.var));
      });
      reject(bytes, m -> {
        var target = new LabelNode();
        m.instructions.insertBefore(intersection(m), target);
        m.instructions.insertBefore(requireSingleReturn(m, ID), new JumpInsnNode(GOTO, target));
      });
      reject(bytes, m -> {
        var target = new LabelNode();
        m.instructions.insertBefore(intersection(m), target);
        for (var n = intersection(m).getNext(); n != null; n = n.getNext())
          if (n.getOpcode() == IFNE) { ((JumpInsnNode) n).label = target; break; }
      });
    }
    reject(output, m -> calls(m, INVOKEVIRTUAL, V, "set", null).get(1).name = "copy");
    reject(output, m -> ((VarInsnNode) previousMeaningful(calls(m, INVOKESTATIC, V, "add", null).get(0))).var = 2);
    reject(output, m -> {
      for (var n : m.instructions) if (n instanceof FrameNode f) { f.local.set(2, TOP); break; }
    });
    var node = readClass(input);
    var helper = intersection(method(node));
    var utility = readClass(resource(helper.owner));
    var code = requireMethod(utility, helper.name, helper.desc).instructions;
    code.insert(new InsnNode(POP));
    code.insert(new VarInsnNode(ALOAD, 0));
    var modified = new ClassLoader(LOADER) {
      @Override public InputStream getResourceAsStream(String name) {
        return name.equals(helper.owner + ".class") ? new ByteArrayInputStream(writeClass(utility))
            : super.getResourceAsStream(name);
      }
    };
    expectMismatch(new ContrailVectorReuse(modified), node);

    // An earlier independent render edit must reach the serialized candidate intact.
    method(node).instructions.insert(new InsnNode(NOP));
    var composed = method(readClass(apply(writeClass(node), "APPLIED")));
    check(countOpcode(composed, NOP) == 1, "lost earlier render edit");
  }

  private static void reject(byte[] bytes, Consumer<MethodNode> edit) {
    var node = readClass(bytes);
    edit.accept(method(node));
    expectMismatch(new ContrailVectorReuse(LOADER), node);
  }

  private static void expectMismatch(ContrailVectorReuse patch, ClassNode node) {
    try {
      patch.match(node);
      throw new AssertionError("accepted damaged contrail geometry");
    } catch (StructuralMismatchException expected) {}
  }

  // Keep the actual game method, frames, vector operations and both native utility calls.
  // Redirect graphics to the recorder and reenter just as all four endpoints are live.
  private static MethodHandle renderer(byte[] bytes) throws Exception {
    var m = method(readClass(bytes));
    m.access |= ACC_STATIC;
    m.desc = "(L" + TARGET + ";F)V";
    var field = onlyField(m, GETFIELD, TARGET, "contrails", "Ljava/util/Map;", "contrails");
    m.instructions.set(field, new MethodInsnNode(INVOKEVIRTUAL, TARGET, "getContrails", "()Ljava/util/Map;"));
    m.instructions.insertBefore(intersection(m), new MethodInsnNode(INVOKESTATIC, SELF, "reenter", "()V"));
    int draws = 0;
    for (var n : m.instructions) {
      if (!(n instanceof MethodInsnNode c)) continue;
      if (c.owner.equals("com/fs/graphics/Texture")) {
        c.setOpcode(INVOKESTATIC);
        c.desc = "(Ljava/lang/Object;)V";
      } else if (c.owner.startsWith("com/fs/graphics/util/")) c.name = "color";
      else if (!c.owner.equals("org/lwjgl/opengl/GL11")) continue;
      c.owner = SELF;
      draws++;
    }
    check(draws == 17, "draw sites");
    var writer = new ClassWriter(0);
    writer.visit(V17, ACC_PUBLIC, SELF + "$Draw", null, "java/lang/Object", null);
    m.accept(writer);
    writer.visitEnd();
    var lookup = MethodHandles.lookup().defineHiddenClass(writer.toByteArray(), true);
    return lookup.findStatic(lookup.lookupClass(), "render",
        MethodType.methodType(void.class, ContrailEngineV2.class, float.class));
  }

  private static ContrailEngineV2 scene(int seed) {
    var engine = new ContrailEngineV2();
    var r = new Random(seed);
    for (int j = 0; j < 3; j++) {
      var c = new Contrail();
      c.color = new Color(r.nextInt(), true);
      c.blendMode = j == 1 ? BlendMode.GLOW : null;
      if (j == 0) c.lastPoint = new Vector2f(2, 3);
      for (int i = 0; i < (seed + j) % 39; i++) {
        var p = new ContrailPoint();
        p.duration = r.nextFloat() * 2;
        p.elapsed = r.nextFloat();
        p.maxBrightness = r.nextFloat();
        p.texCoord = r.nextFloat();
        p.width = 10 * r.nextFloat();
        p.fadeOut = r.nextInt(9) == 0;
        p.point = new Vector2f(r.nextInt(15), r.nextInt(15));
        p.perp = seed % 4 == 0 ? new Vector2f(0, 1) : new Vector2f(r.nextFloat() - .5f, r.nextFloat() - .5f);
        c.points.add(p);
      }
      engine.getContrails().put(j, c);
    }
    return engine;
  }

  private static final int[] trace = new int[16000];
  private static int size, recursions;
  private static MethodHandle nested;

  private static int[] render(MethodHandle draw, ContrailEngineV2 engine, float alpha, boolean recurse)
      throws Throwable {
    size = 0;
    nested = recurse ? draw : null;
    draw.invokeExact(engine, alpha);
    for (var c : engine.getContrails().values()) for (var p : c.points) {
      add(p.fadeOut ? 1 : 0);
      f(p.elapsedWhenFadeOut); f(p.origMax); f(p.lastProximityMult); f(p.maxBrightness);
      f(p.point.x); f(p.point.y); f(p.perp.x); f(p.perp.y);
    }
    return Arrays.copyOf(trace, size);
  }

  public static void reenter() throws Throwable {
    if (nested == null) return;
    var draw = nested;
    nested = null;
    recursions++;
    draw.invokeExact(scene(23), .5f);
  }

  private static void check(boolean ok, String detail) { if (!ok) throw new AssertionError(detail); }
  private static void add(int v) { trace[size++] = v; }
  private static void f(float v) { add(Float.floatToRawIntBits(v)); }
  public static void glEnable(int v) { add(1); add(v); }
  public static void glBlendFunc(int v, int w) { add(2); add(v); add(w); }
  public static void bind(Object texture) { add(3); check(texture == null, "fixture texture"); }
  public static void glBegin(int v) { add(4); add(v); }
  public static void glTexCoord2f(float x, float y) { add(5); f(x); f(y); }
  public static void glVertex2f(float x, float y) { add(6); f(x); f(y); }
  public static void glEnd() { add(7); }
  public static void color(Color c, int a) { add(8); add(c.getRGB()); add(a); }
  public static void color(Color c, float a) { add(9); add(c.getRGB()); f(a); }
}
