import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.core.TextureCapture;
import com.starsector.prepatcher.headless.core.ContrailEvents;
import com.starsector.prepatcher.headless.core.ContrailProbe;
import com.starsector.prepatcher.headless.core.CollisionProbe;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.combat.CombatEngine;
import com.starsector.prepatcher.headless.CombatSeeds;
import com.starsector.prepatcher.headless.client.FrameArchive;
import com.starsector.prepatcher.headless.client.FrameSampler;
import com.starsector.prepatcher.headless.client.SceneWriter;
import com.starsector.prepatcher.headless.compat.ProjectileScan;
import com.starsector.prepatcher.headless.compat.CombatEffects;
import com.starsector.prepatcher.headless.compat.DivisionWaves;
import com.starsector.prepatcher.headless.core.CombatSession.Order;
import com.starsector.prepatcher.headless.core.CombatSession;
import com.starsector.prepatcher.headless.core.StandaloneBattle;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import probe.HeldInput;
import probe.RunPhase;

/** Drives the experimental RC10 scenarios. Input files and optional observers live outside the step. */
final class CombatRun {
  private static final int SAMPLE_MS = Integer.getInteger("sampleFrames", 0);
  static Map<Integer, List<Order>> script(Path path, int steps, int[] ids) throws IOException {
    if (!Files.exists(path)) return Map.of();
    Map<Integer, List<Order>> commands = new LinkedHashMap<>();
    int previous = 0;
    for (String line : Files.readAllLines(path)) {
      if (line.isBlank() || line.startsWith("#")) continue;
      String[] f = line.split("\t", -1);
      if (f.length != 6) throw new IllegalArgumentException("Expected tick, deployment index, command, x, y, group");
      int index = Integer.parseInt(f[1]);
      if (index < 0 || index >= ids.length) throw new IllegalArgumentException("Unknown deployment index " + index);
      Order order = new Order(Integer.parseInt(f[0]), ids[index], ShipCommand.valueOf(f[2]), Float.parseFloat(f[3]),
          Float.parseFloat(f[4]), Integer.parseInt(f[5]));
      if (order.tick() < previous || order.tick() > steps) throw new IllegalArgumentException("Order out of sequence");
      commands.computeIfAbsent(order.tick(), k -> new ArrayList<>()).add(order);
      previous = order.tick();
    }
    return commands;
  }

  /** Reuse the material loader only. Each mission owns a new engine, command clock, IDs and streams. */
  static void series(int steps, String scenario, long first) throws Exception {
    var seeds = new ArrayList<Long>();
    seeds.add(first);
    String more = System.getProperty("nextSeeds");
    if (more != null) for (String value : more.split(",", -1)) seeds.add(Long.parseLong(value));
    int index = 0;
    for (long seed : seeds) {
      index++;
      Path folder = Path.of("..");
      if (index > 1) folder = Files.createDirectory(folder.resolve("battle-" + index));
      // stderr from a mod can interleave with the individual writes of printf.
      String marker = " index=" + index + " seed=" + seed;
      System.out.println("[Battle] begin" + marker);
      RunPhase.current = "setup";
      try (var battle = StandaloneBattle.open()) {
        DivisionWaves.reset();
        SimulationRandom.start(seed);
        runMission(battle, steps, scenario, seed, folder);
        DivisionWaves.finish(Global.getCombatEngine());
      }
      Monitor.report(Math.multiplyExact(steps, index));
      System.out.println("[Battle] end" + marker);
    }
    RunPhase.current = "after";
  }

  private static void runMission(StandaloneBattle battle, int steps, String scenario, long seed, Path folder)
      throws Exception {
    try {
      ContrailProbe.begin(System.getProperty("contrails", "engine"), Boolean.getBoolean("scene") || SAMPLE_MS > 0);
      try {
        try {
          prepareAndPlay(battle, steps, scenario, seed, folder);
        } finally {
          battle.finishInput();
        }
      } finally {
        ContrailEvents.end();
      }
    } finally {
      SimulationRandom.report();
    }
  }

  private static void prepareAndPlay(StandaloneBattle battle, int steps, String scenario, long seed, Path folder)
      throws Exception {
    // The controlled comparison runs its own 18 independent RNG fixtures before tick zero.
    CombatSetup fixture;
    if (scenario.equals("mixed")) {
      fixture = CombatSetup.prepare(battle);
      MixedHit.run(fixture.engine(), fixture.deployed().get(0), fixture.deployed().get(1));
    } else fixture = null;
    try {
      withObservers(seed, folder, observers -> {
        var setup = fixture == null ? CombatSetup.prepare(battle) : fixture;
        play(setup.engine(), setup.deployed(), observers, steps, scenario);
        return steps;
      });
    } finally {
      HeldInput.reset();
    }
  }

  @FunctionalInterface
  interface Operation {
    int run(Observers observers) throws Exception;
  }

  private static FrameSampler sampler(Path folder) throws java.io.IOException {
    if (SAMPLE_MS == 0) return null;
    if (!Boolean.getBoolean("liveView")) return new FrameSampler(folder, SAMPLE_MS);
    boolean bindings = Boolean.getBoolean("captureTextures");
    if (Boolean.getBoolean("liveMagic")) {
      var resources = Set.copyOf(Files.readAllLines(Path.of("../textures.txt")));
      if (Boolean.getBoolean("liveTrails"))
        return FrameSampler.liveTrails(folder, SAMPLE_MS, view -> TextureCapture.publishPending(), resources);
      return FrameSampler.liveMagic(folder, SAMPLE_MS, TextureCapture::publishPending, resources);
    }
    return FrameSampler.live(folder, SAMPLE_MS, bindings, Boolean.getBoolean("liveEffects"),
        bindings ? TextureCapture::publishPending : null);
  }

  /** Use one capture path for both missions and engagements in a campaign. */
  static int withObservers(long seed, Path folder, Operation operation) throws Exception {
    var seeds = new CombatSeeds(seed, 1);
    int traceRng = Boolean.getBoolean("traceStreams") ? Integer.MAX_VALUE : Integer.getInteger("traceRng", 0);
    try (var reader = sampler(folder)) {
      ProjectileScan.start();
      int ticks;
      try (var effects = CombatEffects.open(seeds, SimulationRandom::stingerDraw);
          var archive =
              Boolean.getBoolean("scene") ? new FrameArchive(new SceneWriter(folder.resolve("scene.tsv"))) : null;
          var view = reader == null && archive == null ? null : new SceneEvents(effects, seeds);
          var trace = Boolean.getBoolean("traceState") ? new StateTrace(folder.resolve("state.tsv")) : null) {
        ticks = operation.run(new Observers(effects, view, archive, reader, trace, traceRng, folder));
      } finally {
        ProjectileScan.finish();
      }
      if (reader != null) reader.complete(ticks);
      return ticks;
    }
  }

  private static void play(CombatEngine engine, List<ShipAPI> deployed, Observers observers, int steps, String scenario)
      throws Exception {
    var effects = observers.effects();
    DebrisEvents.requireInstalled();
    var a = deployed.get(0);
    var b = deployed.get(1);
    boolean splinter = scenario.equals("splinter");
    var held = HeldInput.script(Path.of("../held-input.tsv"), steps);
    var battle = new CombatSession(engine, effects, Boolean.getBoolean("captureTextures"));
    int[] ids = deployed.stream().mapToInt(effects::id).toArray();
    var orders = script(Path.of("../orders.tsv"), steps, ids);
    var controlled = new BitSet();
    for (var group : orders.values()) for (Order order : group) controlled.set(order.ship());
    for (int i = 0; i < ids.length; i++) {
      if (controlled.get(ids[i])) battle.control(ids[i]);
      System.out.printf("[Probe] deployment=%d id=%d manual=%s%n", i, ids[i], controlled.get(ids[i]));
    }
    if (scenario.equals("damage")) FirstHit.check(engine, a, b, observers.events());
    if (splinter) Impact.attach(engine, a, b);
    observers.commit(battle, engine);
    RunPhase.current = "advance";
    float elapsed = engine.getTotalElapsedTime(false);
    int peak = 0;
    float maxFlux = 0;
    var clock = java.lang.management.ManagementFactory.getThreadMXBean();
    boolean timeCpu = clock.isCurrentThreadCpuTimeSupported() && clock.isThreadCpuTimeEnabled();
    long cpuStart = timeCpu ? clock.getCurrentThreadCpuTime() : -1;
    long started = System.nanoTime();
    for (int step = 1; step <= steps; step++) {
      if (FacingTrace.ENABLED) FacingTrace.tick = step;
      held.advance(step);
      if (splinter) Impact.tick = step;
      battle.step(orders.getOrDefault(step, List.of()));
      if (battle.tick() != step) throw new IllegalStateException("Tick not committed");
      observers.commit(battle, engine);
      peak = Math.max(peak, engine.getProjectiles().size());
      maxFlux = Math.max(maxFlux, a.getCurrFlux() + b.getCurrFlux());
      if (step % 60 == 0 || step == steps)
        System.out.printf(Locale.ROOT, "[Probe] step=%d elapsed=%.4f a=%s b=%s hp=%.1f/%.1f shots=%d rng=%016x%n", step,
            engine.getTotalElapsedTime(false), a.getLocation(), b.getLocation(), a.getHitpoints(), b.getHitpoints(),
            engine.getProjectiles().size(), SimulationRandom.fingerprint());
    }
    double seconds = (System.nanoTime() - started) / 1e9;
    long cpuEnd = timeCpu ? clock.getCurrentThreadCpuTime() : -1;
    float advanced = engine.getTotalElapsedTime(false) - elapsed;
    if (!(advanced > 0)) throw new IllegalStateException("Simulation stalled");
    RunPhase.current = "setup";
    System.out.printf(Locale.ROOT, "[Probe] peak_projectiles=%d max_total_flux=%.1f ticks=%d wall=%.4f game=%.4f%n",
        peak, maxFlux, steps, seconds, advanced);
    System.out.printf("[Timing] combat mainCpuNs=%d%n", cpuStart >= 0 && cpuEnd >= cpuStart ? cpuEnd - cpuStart : -1);
    observers.finish(battle, engine);
    FacingTrace.report();
    CombatAdapters.reportDrawing();
    DivisionWaves.report();
    if (splinter) Impact.end(b);
    if (Boolean.getBoolean("contours")) CollisionProbe.contours();
  }

  record Observers(CombatEffects effects, SceneEvents events, FrameArchive archive, FrameSampler reader,
      StateTrace trace, int traceRng, Path folder) {
    /** One read after the measured loop, without a trace or scene reader in the loop. */
    void finish(CombatSession session, CombatEngine engine) throws IOException {
      if (!Boolean.getBoolean("finalState")) return;
      try (var last = new StateTrace(folder.resolve("state.tsv"))) {
        last.commit(engine, session.tick());
      }
    }

    void commit(CombatSession session, CombatEngine engine) throws IOException {
      boolean dump = traceRng > 0 && session.tick() <= traceRng;
      if (events == null && trace == null && !dump) return;
      long rng = SimulationRandom.fingerprint();
      if (dump) SimulationRandom.dump(session.tick());
      if (trace != null) trace.commit(engine, session.tick());
      if (events == null) {
        if (rng != SimulationRandom.fingerprint()) throw new IllegalStateException("Recording consumed simulation RNG");
        return;
      }
      var view = session.view();
      if (view != session.view() || view.tick() != session.tick())
        throw new IllegalStateException("Unstable combat view");
      var frame = events.commit(view, rng);
      if (reader != null) reader.publish(frame);
      if (archive != null) archive.publish(frame);
    }
  }
}
