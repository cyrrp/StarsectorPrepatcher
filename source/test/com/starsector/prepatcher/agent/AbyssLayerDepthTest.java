package com.starsector.prepatcher.agent;

import static com.starsector.prepatcher.agent.bytecode.ClassIO.*;
import static com.starsector.prepatcher.agent.bytecode.Contract.*;
import static com.starsector.prepatcher.agent.bytecode.Markers.*;
import static com.starsector.prepatcher.agent.bytecode.Queries.*;
import static com.starsector.prepatcher.agent.hyperspace.HyperspacePatches.*;
import static org.objectweb.asm.Opcodes.*;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.terrain.HyperspaceTerrainPlugin;
import com.starsector.prepatcher.agent.hyperspace.*;
import com.starsector.prepatcher.agent.presentation.PresentationStructuralContract;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Random;
import java.util.function.Consumer;
import java.util.jar.JarFile;
import org.objectweb.asm.tree.*;

public final class AbyssLayerDepthTest {
  private static final String ID = "abyssLayerDepth";
  private static final String STATUS = "starsector.prepatcher.patchStatus." + HYPER_TERRAIN.replace('/', '.') + ".";
  private static final String RENDER = "(Lcom/fs/starfarer/api/campaign/CampaignEngineLayers;"
      + "Lcom/fs/starfarer/api/combat/ViewportAPI;)V";
  private static final String FIXTURE = AbyssLayerDepthTest.class.getName().replace('.', '/') + "$Fixture";
  private static final PrepatcherConfig CONFIG = PrepatcherConfig.load(null);

  public static void main(String[] args) throws Exception {
    if (args.length == 0)
      throw new IllegalArgumentException("Expected native starfarer_obf.jar or starfarer.api.jar path(s)");
    for (String file : args) {
      Path core = Path.of(file).toAbsolutePath();
      if (!Files.isRegularFile(core)) throw new IllegalArgumentException("Missing native jar " + core);
      Path api = core.resolveSibling("starfarer.api.jar");
      try (var jar = new JarFile(api.toFile())) {
        byte[] input = jar.getInputStream(jar.getJarEntry(HYPER_TERRAIN + ".class")).readAllBytes();
        byte[] base = jar.getInputStream(jar.getJarEntry(BASE_TILED + ".class")).readAllBytes();
        byte[] alone = apply(input, null, "APPLIED");
        apply(alone, null, "ALREADY_APPLIED");
        byte[] earlier = apply(input, "APPLIED", null);
        byte[] full = apply(input, "APPLIED", "APPLIED");
        apply(full, "ALREADY_APPLIED", "ALREADY_APPLIED");
        apply(earlier, "ALREADY_APPLIED", "APPLIED");
        damage(earlier, full);
        run(core, base, earlier, false);
        run(core, base, alone, true);
        run(core, base, full, true);
        System.out.println("OK abyss layer depth " + api);
      }
    }
  }

  private static byte[] apply(byte[] input, String previous, String expected) {
    var envelope = new StructuralPatchEnvelope(CONFIG);
    var state = new StructuralPatchEnvelope.TransformState(HYPER_TERRAIN, input,
        PresentationStructuralContract.inspect(HYPER_TERRAIN, input, CONFIG));
    String[] ids = {"skipNoOpTerrainLayer", "terrainRandomReuse", "automatonInternalReads", ID};
    for (var id : ids) System.clearProperty(STATUS + id);
    envelope.apply(state, ids[0], previous != null, new NoOpTerrainLayerSkip());
    envelope.apply(state, ids[1], previous != null, new TerrainRandomReuse(1));
    envelope.apply(state, ids[2], previous != null, new AutomatonInternalReads());
    envelope.apply(state, ID, expected != null, new AbyssLayerDepth());
    if (!envelope.validateFinalComposition(state) || state.compositionFailed) throw new AssertionError("composition");
    envelope.finalizeAppliedPatches(state);
    for (var id : ids) {
      String status = System.getProperty(STATUS + id);
      if (!Objects.equals(status, id.equals(ID) ? expected : previous)) throw new AssertionError(id + " " + status);
    }
    boolean changed = "APPLIED".equals(previous) || "APPLIED".equals(expected);
    if (state.changed != changed || (!changed && state.bytes != input)) throw new AssertionError("unexpected mutation");
    return state.bytes;
  }

  private static MethodNode quad(ClassNode node) {
    return requireMethod(node, "renderQuad", "(IIFFFFFFFFF)V");
  }

  private static void reject(byte[] bytes, Consumer<ClassNode> damage) {
    var node = readClass(bytes);
    damage.accept(node);
    apply(writeClass(node), "ALREADY_APPLIED", "SKIPPED_STRUCTURAL");
  }

  private static void damage(byte[] earlier, byte[] full) {
    reject(earlier, n -> addPatchMarker(n, ID));
    reject(earlier, n -> n.fields.add(new FieldNode(ACC_PRIVATE, "smo$abyssPlayer", "I", null, null)));
    reject(earlier, n -> requireMethod(n, "render", RENDER).instructions.insert(new InsnNode(NOP)));
    reject(earlier, n -> calls(quad(n), INVOKEINTERFACE, null, "getPlayerFleet", null).get(0).name = "otherFleet");
    reject(earlier, n -> {
      var read = only(calls(quad(n), INVOKEVIRTUAL, HYPER_TERRAIN, "getAbyssalDepth", null), ID);
      var guard = requireJump(previousMeaningful(previousMeaningful(previousMeaningful(read))), IFNULL, ID);
      guard.setOpcode(IFNONNULL);
    });
    reject(full, n -> n.fields.remove(uniqueField(n, PATCH_MARKER_PREFIX + ID)));
    reject(full, n -> uniqueField(n, "smo$abyssDepth").access &= ~ACC_TRANSIENT);
    reject(full, n -> {
      var read = only(calls(quad(n), INVOKEVIRTUAL, HYPER_TERRAIN, "smo$readLayerDepth", null), ID);
      var guard = requireJump(previousMeaningful(previousMeaningful(previousMeaningful(read))), IFNULL, ID);
      guard.label = new LabelNode();
      quad(n).instructions.insert(guard, guard.label);
    });
    reject(full, n -> requireMethod(n, "render", RENDER).tryCatchBlocks.get(0).type = "java/lang/Exception");
    reject(full, n -> requireMethod(n, "smo$renderAbyssLayer", RENDER).instructions.insert(new InsnNode(NOP)));
    reject(full, n -> calls(quad(n), INVOKEVIRTUAL, HYPER_TERRAIN, "smo$readLayerDepth", null).get(0).name =
        "getAbyssalDepth");
    reject(full, n -> {
      var helper = n.methods.stream().filter(m -> m.name.equals("smo$readLayerDepth")).findFirst().orElseThrow();
      calls(helper, INVOKEVIRTUAL, HYPER_TERRAIN, "getAbyssalDepth", null).get(1).setOpcode(INVOKESPECIAL);
    });
  }

  // Exercise native render and renderQuad without GL. Observe the actual color produced by Misc.
  private static void run(Path core, byte[] base, byte[] terrain, boolean cached) throws Exception {
    var parent = readClass(base);
    var draw = requireMethod(parent, "render", RENDER);
    parent.methods.remove(draw);
    var stub = new MethodNode(ACC_PUBLIC, "render", RENDER, null, null);
    stub.visitVarInsn(ALOAD, 0);
    stub.visitMethodInsn(INVOKESTATIC, FIXTURE, "draw", "(Ljava/lang/Object;)V", false);
    stub.visitInsn(RETURN);
    stub.visitMaxs(1, 3);
    parent.methods.add(stub);

    var target = readClass(terrain);
    var quad = quad(target);
    var scale = only(calls(quad, INVOKESTATIC, "com/fs/starfarer/api/util/Misc", "scaleColorOnly", null), ID);
    quad.instructions.insert(scale, new MethodInsnNode(INVOKESTATIC, FIXTURE, "observe",
        "(Ljava/awt/Color;)Ljava/awt/Color;", false));
    URL[] urls = {core.toUri().toURL(), core.resolveSibling("starfarer.api.jar").toUri().toURL(),
        core.resolveSibling("lwjgl_util.jar").toUri().toURL(), core.resolveSibling("json.jar").toUri().toURL(),
        AbyssLayerDepthTest.class.getProtectionDomain().getCodeSource().getLocation(),
        PrepatcherConfig.class.getProtectionDomain().getCodeSource().getLocation()};
    try (var loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
      @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
        String owner = name.replace('.', '/');
        if (!owner.equals(BASE_TILED) && !owner.equals(HYPER_TERRAIN)) return super.findClass(name);
        byte[] bytes = writeClass(owner.equals(BASE_TILED) ? parent : target);
        return defineClass(name, bytes, 0, bytes.length);
      }
    }) {
      loader.loadClass(FIXTURE.replace('/', '.')).getMethod("run", boolean.class).invoke(null, cached);
    }
  }

  public static final class Fixture extends HyperspaceTerrainPlugin {
    private static final RuntimeException STOP = new RuntimeException(), FAIL = new RuntimeException();
    private static CampaignFleetAPI player;
    private static Color tint;
    private int calls;
    private float depth;
    private Runnable pass;

    private Fixture() {
      tiles = new int[1][1];
      activeCells = new CellStateTracker[1][1];
    }

    @Override public float getAbyssalDepth(SectorEntityToken token) {
      if (token == null || token != player) throw new AssertionError("wrong player");
      calls++;
      return depth;
    }

    @Override public Color getRenderColor() { return Color.WHITE; }
    @Override protected float[] getThetaAndRadius(Random random, float w, float h) { throw STOP; }
    public static void draw(Object instance) { ((Fixture) instance).pass.run(); }
    public static Color observe(Color color) { return tint = color; }

    private void quads(int count, int brightness) {
      for (int i = 0; i < count; i++) {
        tint = Color.WHITE;
        try {
          renderQuad(0, 0, 1, 1, 2, 2, 0, 0, 1, 1, 0);
          throw new AssertionError("quad skipped");
        } catch (RuntimeException e) {
          if (e != STOP) throw e;
        }
        if (!tint.equals(new Color(brightness, brightness, brightness))) throw new AssertionError("tint " + tint);
      }
    }

    private static <T> T mock(Class<T> type) {
      return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
          (p, m, a) -> switch (m.getName()) {
            case "getPlayerFleet" -> player;
            case "getBoolean" -> false;
            case "getColor" -> Color.WHITE;
            case "getInt" -> 1;
            case "getFloat" -> 1f;
            default -> throw new AssertionError(m);
          }));
    }

    public static void run(boolean cached) throws Exception {
      var t = new Fixture();
      var a = mock(CampaignFleetAPI.class);
      var b = mock(CampaignFleetAPI.class);
      player = a;
      Global.setSector(mock(SectorAPI.class));
      Global.setSettings(mock(SettingsAPI.class));
      t.pass = () -> {};
      t.render(BASE, null);
      t.pass = () -> t.quads(100, 255);
      t.render(BASE, null);
      t.depth = .5f;
      t.pass = () -> t.quads(100, 127);
      t.render(BASE_OVER, null);
      if (t.calls != (cached ? 2 : 200)) throw new AssertionError("two layers " + t.calls);
      if (!cached) return;

      var field = HyperspaceTerrainPlugin.class.getDeclaredField("smo$abyssPlayer");
      field.setAccessible(true);
      var active = HyperspaceTerrainPlugin.class.getDeclaredField("smo$abyssActive");
      active.setAccessible(true);
      t.pass = () -> {
        try {
          if (active.getBoolean(t)) throw new AssertionError("cache during null layer");
        } catch (IllegalAccessException e) {
          throw new AssertionError(e);
        }
      };
      t.render(null, null);
      t.calls = 0;
      t.pass = () -> {
        player = null;
        t.quads(1, 255);
        player = a;
        t.quads(2, 127);
        player = b;
        t.depth = .75f;
        t.quads(2, 63);
        throw FAIL;
      };
      try {
        t.render(BASE, null);
        throw new AssertionError("exception swallowed");
      } catch (RuntimeException e) {
        if (e != FAIL) throw e;
      }
      if (t.calls != 2 || field.get(t) != null) throw new AssertionError("player swap or exceptional exit");
      t.quads(2, 63);
      if (t.calls != 4) throw new AssertionError("unscoped cache");

      t.calls = 0;
      t.pass = () -> {
        t.depth = .25f;
        t.quads(2, 191);
        for (boolean fail : new boolean[]{false, true}) {
          t.pass = () -> {
            t.depth = .75f;
            t.quads(2, 63);
            if (fail) throw FAIL;
          };
          try {
            t.render(BASE, null);
            if (fail) throw new AssertionError("nested exception swallowed");
          } catch (RuntimeException e) {
            if (!fail || e != FAIL) throw e;
          }
          t.quads(2, 191);
        }
        if (t.getProximitySoundFactor() != .75f) throw new AssertionError("audio used the cached tint");
      };
      t.render(BASE, null);
      if (t.calls != 4 || field.get(t) != null || active.getBoolean(t))
        throw new AssertionError("nested cache " + t.calls);
    }
  }
}
