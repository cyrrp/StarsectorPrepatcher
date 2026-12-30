import com.starsector.prepatcher.headless.core.CombatMission;
import com.starsector.prepatcher.headless.core.GameResources;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.SimulationRandomStream;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.core.InputClock;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.Locale;
import org.lwjgl.opengl.*;
import static org.lwjgl.opengl.GL11.*;

public final class NativeTest {
  static final boolean finalOnly = Boolean.getBoolean("finalState");
  static final boolean FR = Boolean.getBoolean("frTest");
  static final boolean split = Boolean.getBoolean("split"), center = Boolean.getBoolean("center");
  static final java.util.Random stars = new java.util.Random(Long.getLong("seed") ^ 0x78914L);
  static int starsUsed, jitterDraws, jitterSeeds;
  static final boolean jitter = Boolean.getBoolean("separateRender");
  static final java.util.Random jitterRandom = new java.util.Random(Long.getLong("seed") ^ 0x9322L);
  public static double noise(int slot) {
    if (!"render".equals(drawing) || !SimulationRandom.active()) return SimulationRandom.draw(slot);
    require(slot == SimulationRandom.Domain.RENDER.ordinal(), "Unexpected jitter domain");
    jitterDraws++;
    return jitterRandom.nextDouble();
  }
  public static long noiseSeed(long original, int slot) {
    if (!"render".equals(drawing) || !SimulationRandom.active()) return SimulationRandom.gameSeed(original, slot);
    require(slot == SimulationRandom.Domain.RENDER.ordinal(), "Unexpected jitter seed domain");
    jitterSeeds++;
    return jitterRandom.nextLong();
  }
  public static double star(int slot) {
    if (setup == null || !SimulationRandom.active()) return SimulationRandom.draw(slot);
    require(slot == SimulationRandom.Domain.ENGINE.ordinal(), "Unexpected star domain");
    starsUsed++;
    return stars.nextDouble();
  }
  static CombatMission mission;
  static CombatSetup setup;
  static CombatEffects ids;
  static StateTrace trace;
  static int steps, draws, swaps, maps;
  static boolean image;
  static long[] sampled;
  // Record exactly where the observed draws occurred. No extra random values are consumed.
  static void boundary(String phase) {
    if (finalOnly) return;
    var domains = SimulationRandom.Domain.values();
    if (sampled == null) sampled = new long[3 * domains.length];
    StringBuilder row = null;
    for (int i = 0; i < sampled.length; i++) {
      long n = ((SimulationRandomStream) SimulationRandom.stream(i)).calls();
      if (n == sampled[i]) continue;
      if (row == null) row = new StringBuilder("[RngPhase] afterStep=").append(steps).append(" phase=").append(phase);
      row.append(" ").append(domains[i % domains.length]).append(switch (i / domains.length) {
        case 0 -> "";
        case 1 -> ".seed";
        default -> ".shuffle";
      }).append("=").append(n - sampled[i]);
      sampled[i] = n;
    }
    if (row != null) System.out.println(row);
  }
  static long preDraw;
  static String drawing;
  static final class Limit extends RuntimeException {}
  static final boolean splinter = "splinter".equals(Boot.scenario);
  static double armorBeforeDraw;
  static float hpBeforeDraw;

  // Same on-hit input as Impact.attach. The reference leaves the original
  // renderInWorldCoords in charge of the timer and listens for its own HE callback.
  static void attachSplinter(ShipAPI source, ShipAPI victim) throws Exception {
    var engine = setup.engine();
    var type = Impact.pluginType(engine);
    require(
        java.util.Arrays.stream(type.getDeclaredMethods()).noneMatch(m -> m.getName().equals("advanceDelayedDamage")),
        "Expected Vayra's native callback");
    Impact.inject(engine, source, victim, type, (param, target, result) -> {
      if (target == victim && result.getType() == DamageType.HIGH_EXPLOSIVE && StackWalker.getInstance().walk(s -> s
          .anyMatch(f -> f.getClassName().equals(type.getName()) && f.getMethodName().equals("renderInWorldCoords")))) {
        // CombatState.traverse calls B.new(CombatViewport) just after CombatEngine.render.
        require("new".equals(drawing), "Vayra HE outside native world drawing");
        Impact.applied++;
        // RC10 renders before advancing, so this is the next recorded state.
        if (Impact.firstHE < 0) Impact.firstHE = steps + 1;
        System.out.printf(Locale.ROOT,
            "IMPACT step=%d phase=draw.new time=%.6f type=%s armorDamage=%.6f hullDamage=%.6f shield=%.6f%n", steps + 1,
            engine.getTotalElapsedTime(false), result.getType(), result.getTotalDamageToArmor(),
            result.getDamageToHull(), result.getDamageToShields());
      }
    });
  }
  static void require(boolean ok, String message) {
    if (!ok) throw new IllegalStateException(message, NativeAgent.issue);
  }
  static Class<?> gl;
  static int glError() throws Exception {
    return (Integer) gl.getMethod("glGetError").invoke(null);
  }
  static String glString(int key) throws Exception {
    return (String) gl.getMethod("glGetString", int.class).invoke(null, key);
  }
  static void context() throws Exception {
    Display.setDisplayMode(new DisplayMode(1024, 768));
    if (FR) {
      var bridge = Class.forName("com.genir.renderer.bridge.commands.Display");
      bridge.getMethod("create", PixelFormat.class).invoke(null, new PixelFormat().withStencilBits(8));
      bridge.getMethod("setVSyncEnabled", boolean.class).invoke(null, false);
    } else {
      Display.create(new PixelFormat().withStencilBits(8));
      Display.setVSyncEnabled(false);
    }
    gl = FR ? Class.forName("com.genir.renderer.bridge.commands.GL11") : GL11.class;
    System.out.println("[Reference] GL=" + glString(GL_RENDERER) + " version=" + glString(GL_VERSION));
    require(glString(GL_RENDERER).contains("llvmpipe"), "Not Mesa software GL");
  }
  public static void unexpected() {
    throw new IllegalStateException("Unexpected initial advance");
  }
  public static void spawn() throws Exception {
    var ce = CombatEngine.getInstance();
    require(setup == null && mission != null && mission.engine() == ce && !ce.isPaused(), "Invalid deploy phase");
    ce.setShowDeploymentDialog(false);
    ce.getViewport().set(-512, -384, 1024, 768);
    ce.getViewport().setScale(1f);
    if (center) ce.getViewport().setExternalControl(true);
    setup = CombatSetup.deploy(mission);
    require(setup.engine() == ce && setup.deployed().size() == 2, "Wrong mission");
    ids.register(ce.getShips());
    ce.getProjectiles();
    ce.getMissiles();
    ce.getBeams();
    if (splinter) attachSplinter(setup.deployed().get(0), setup.deployed().get(1));
    boundary("setup");
    record();
  }
  static void record() throws Exception {
    var ce = setup.engine();
    require(NativeAgent.issue == null && ce == Global.getCombatEngine(), "No active engine");
    if (finalOnly && steps != Boot.steps) return;
    if (!finalOnly) SimulationRandom.dump(steps);
    trace.commit(ce, ids, steps);
  }
  public static void mapStep() {
    boundary("outside");
    InputClock.advance(++maps);
    require(maps == steps + 1, "Map out of sequence");
  }
  public static void before(float dt) {
    var v = setup.engine().getViewport();
    if (steps < 3) System.out.printf("[Reference] before=%d stars=%d viewport=%f,%f,%f,%f scale=%f all=%b%n", steps + 1,
        starsUsed, v.getLLX(), v.getLLY(), v.getVisibleWidth(), v.getVisibleHeight(), v.getScale(),
        v.isEverythingNearViewport());
    if (center) require(v.isExternalControl() && v.getLLX() == -512f && v.getLLY() == -384f
        && v.getVisibleWidth() == 1024f && v.getVisibleHeight() == 768f && v.getScale() == 1f, "Camera drift");
    boundary("map-animation-controls");
    require(dt == 1f / 60 && !setup.engine().isPaused() && maps == steps + 1, "Wrong tick " + dt);
  }
  public static void after() throws Exception {
    boundary("advance");
    steps++;
    if (splinter && Impact.firstHE == steps) {
      var victim = setup.deployed().get(1);
      System.out.printf(Locale.ROOT, "IMPACT afterAdvance=%d armor=%.6f hp=%.6f%n", steps, Impact.armor(victim),
          victim.getHitpoints());
    }
    record();
  }
  public static void drawStart(String method) {
    require(setup != null && drawing == null, "Wrong draw phase");
    boundary("outside");
    drawing = method;
    if (splinter && method.equals("new") && Impact.firstHE < 0) {
      var victim = setup.deployed().get(1);
      armorBeforeDraw = Impact.armor(victim);
      hpBeforeDraw = victim.getHitpoints();
      if (steps < 2) System.out.printf(Locale.ROOT, "IMPACT draw=%d afterStep=%d dt=%.9f%n", draws, steps,
          setup.engine().getElapsedInLastFrame());
    }
    if (!finalOnly) preDraw = SimulationRandom.fingerprint();
  }
  public static void drawEnd() {
    boundary("draw." + drawing);
    if (drawing.equals("render")) draws++;
    if (splinter && drawing.equals("new") && Impact.firstHE == steps + 1) {
      var victim = setup.deployed().get(1);
      System.out.printf(Locale.ROOT,
          "IMPACT draw=%d afterStep=%d dt=%.9f armorBefore=%.6f hpBefore=%.6f armorAfter=%.6f hpAfter=%.6f%n", draws,
          steps, setup.engine().getElapsedInLastFrame(), armorBeforeDraw, hpBeforeDraw, Impact.armor(victim),
          victim.getHitpoints());
    }
    if (finalOnly) {
      drawing = null;
      return;
    }
    long hash = SimulationRandom.fingerprint();
    if (hash != preDraw)
      System.out.printf("[Visual] step=%d call=%s before=%016x after=%016x%n", steps, drawing, preDraw, hash);
    drawing = null;
  }
  public static void present() throws Exception {
    if ((image && steps != Boot.steps) || steps == 0) return;
    ByteBuffer buf = ByteBuffer.allocateDirect(1024 * 768 * 3);
    gl.getMethod("glReadBuffer", int.class).invoke(null, GL_BACK);
    gl.getMethod("glReadPixels", int.class, int.class, int.class, int.class, int.class, int.class, ByteBuffer.class)
        .invoke(null, 0, 0, 1024, 768, GL_RGB, GL_UNSIGNED_BYTE, buf);
    buf.rewind();
    require(glError() == 0, "Readback failed");
    byte[] pixels = new byte[buf.capacity()];
    buf.get(pixels);
    int varied = 0;
    for (int i = 3; i < pixels.length; i += 3)
      if (pixels[i] != pixels[0] || pixels[i + 1] != pixels[1] || pixels[i + 2] != pixels[2]) varied++;
    // RC10 draws, advances and then swaps. The pending RGB frame predates this advance.
    System.out.println("[Reference] RGB varied=" + varied + " drawnBeforeStep=" + steps);
    if (varied > 1024 && !image) {
      Files.write(Path.of("../reference.rgb"), pixels, StandardOpenOption.CREATE_NEW);
      image = true;
    }
    if (steps == Boot.steps) {
      require(varied > 1024, "Empty final readback");
      Files.write(Path.of("../last.rgb"), pixels, StandardOpenOption.CREATE_NEW);
    }
  }
  public static void swapped() throws Exception {
    boundary("outside");
    // The FR bridge rejects a synchronous GL read on every swap. Also check each readback and exit.
    if (!FR || steps % 60 == 0) require(glError() == 0, "GL error during frame " + steps);
    swaps++;
    if (steps >= Boot.steps) throw new Limit();
  }
  static void run() throws Exception {
    String pp = System.getProperty("starsector.prepatcher.version");
    String route = FR ? "FR_AGENT_CHAIN" : "JAVA27_STANDARD";
    require((System.getProperty("fr.version") != null) == FR, "FR activation");
    require(pp != null && route.equals(System.getProperty("starsector.prepatcher.javaCompatibilityProfile")),
        "Missing PP");
    require(Path.of("").toRealPath().equals(Path.of("/lab/set/starsector-core")), "Bad stage");
    System.out.println("[Reference] PP=" + pp + " " + route + " FR=" + System.getProperty("fr.version"));
    if (!FR) SwarmCompatibility.register(NativeAgent.inst);
    SimulationRandom.register(NativeAgent.inst);
    NativeAgent.inst.addTransformer(new ArcGeometry(), SimulationRandom.ENCOUNTER);
    System.out.println("[Reference] split=" + split + " center=" + center);
    if (split || jitter) NativeAgent.inst.addTransformer(new Isolate());
    var resources = Boot.configure();
    context();
    Boot.load(resources);
    if (FR) com.fs.starfarer.loading.ResourceLoaderState.class.getMethod("initFastRendering").invoke(null);
    var settings = StarfarerSettings.class.getMethod("new", String.class, float.class);
    settings.invoke(null, "fps", 60f);
    settings.invoke(null, "combatStepsPerFrame", 1f);
    long seed = Long.getLong("seed");
    SimulationRandom.start(seed);
    InputClock.begin(60);
    try (var effects = CombatEffects.open(new CombatSeeds(seed, 1), SimulationRandom::stingerDraw);
        var out = new StateTrace(Path.of("../state.tsv"))) {
      ids = effects;
      trace = out;
      mission = CombatSetup.loadMission();
      var ui = new CombatState();
      require(NativeAgent.installed && NativeAgent.issue == null, "Missing native hooks");
      ui.init(AppDriver.getInstance().getSession());
      GameResources.activate(ui, GameState.COMBAT);
      CombatEngine.getInstance().setStateToReturnTo("Title Screen State");
      try {
        ui.traverse();
        throw new IllegalStateException("Incomplete reference");
      } catch (Limit stop) {}
      if (splinter) Impact.end(setup.deployed().get(1));
      if (split) require(starsUsed > 0 && Isolate.skyInstalled, "No visual split");
      System.out.println("[Reference] stars=" + starsUsed);
      if (jitter) require(Isolate.jitterInstalled && jitterSeeds > 0, "No jitter split");
      require(FacingGuard.installed && FacingGuard.failure == null && TickBoundary.failure == null,
          "Missing shared adapters");
      System.out.println("[Reference] jitter=" + jitter + " doubles=" + jitterDraws + " seeds=" + jitterSeeds);
      ArcGeometry.report();
      if (!FR) SwarmCompatibility.report();
      int err = glError();
      System.out.printf("[Reference] steps=%d map=%d draws=%d swaps=%d image=%b glError=%d time=%s%n", steps, maps,
          draws, swaps, image, err, setup.engine().getTotalElapsedTime(false));
      require(steps == Boot.steps && draws == steps + 1 && swaps == draws && maps == steps && image && err == 0,
          "Bad frame counters");
    } finally {
      InputClock.end();
      SimulationRandom.report();
    }
  }
  public static void main(String[] args) {
    try {
      run();
      System.out.println("[Reference] PASS");
      System.exit(0);
    } catch (Throwable t) {
      t.printStackTrace();
      System.exit(1);
    }
  }
}
