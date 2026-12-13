package bench;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import jdk.jfr.Configuration;
import jdk.jfr.Recording;
import org.lwjgl.opengl.Display;

public final class Scenario {
  private static final long SECOND = 1_000_000_000L;
  private static final long WARM = Integer.getInteger("bench.warm") * SECOND;
  private static final long LENGTH = Integer.getInteger("bench.seconds") * SECOND;
  private static final boolean NO_ENGAGING = Boolean.getBoolean("bench.noEngaging");
  private static final boolean STATIONARY = Boolean.getBoolean("bench.stationary");
  private static final boolean PLACEBO = Boolean.getBoolean("bench.placebo");
  private static final boolean INVERT = Boolean.getBoolean("bench.invert");
  private static final boolean CENSUS = Boolean.getBoolean("bench.census");
  private static final Path OUT = Path.of(System.getProperty("bench.out"));
  static final com.sun.management.ThreadMXBean THREADS =
      (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
  private static final int CAPACITY = Math.toIntExact(LENGTH / 1_000_000 + 1);
  private static final long[] frameNs = new long[CAPACITY], advanceNs = new long[CAPACITY];
  private static final long[] cpuNs = new long[CAPACITY], allocated = new long[CAPACITY];
  private static final float[] posX = new float[CAPACITY], posY = new float[CAPACITY];
  private static long first, ready, start, previous, lastCpu, lastBytes, lastPicks, gameTime;
  private static long advanceStart, advance, lastPickNs;
  private static long firstCollections, firstGcMs, startUptime;
  private static final List<GarbageCollectorMXBean> COLLECTORS = ManagementFactory.getGarbageCollectorMXBeans();
  private static final boolean GC_LOG = Boolean.getBoolean("bench.gcLog");
  private static int frames;
  private static float zoom;
  private static Object campaign;
  private static Field fast;
  private static boolean loading, jumping, flying;
  private static JumpPointAPI gate;
  private static JumpPointAPI.JumpDestination destination;
  private static float fromY, holdX, holdY;
  private static Recording recording;
  private static Field treatment;
  private static int block = -1;
  private static final String ORDER = "ABBABAAB";
  private static final long BLOCK_NS = 2 * SECOND;

  private static long gcTotal(boolean duration) {
    long total = 0;
    for (var collector : COLLECTORS) {
      long value = duration ? collector.getCollectionTime() : collector.getCollectionCount();
      if (value < 0) throw new IllegalStateException("Missing GC metrics for " + collector.getName());
      total += value;
    }
    return total;
  }

  public static void frame(Object state) {
    try {
      long now = System.nanoTime();
      String name = state.getClass().getName();
      if (campaign != null && campaign != state) throw new IllegalStateException("Left campaign");
      if (name.equals("com.fs.starfarer.title.TitleScreenState") && !loading) {
        if (first == 0) first = now;
        if (now - first < SECOND) return;
        if (!BenchPreferences.installed) throw new IllegalStateException("Missing isolated Continue path");
        loading = true;
        Class<?> menu = Class.forName("com.fs.starfarer.title.ooOO$o$o");
        state.getClass().getMethod("menuItemSelected", menu).invoke(state, menu.getField("OO0000").get(null));
      } else if (name.equals("com.fs.starfarer.campaign.CampaignState")) {
        if (campaign == null) {
          campaign = state;
          fast = state.getClass().getDeclaredField("fastForward");
          fast.setAccessible(true);
          first = now;
        }
        if (now - first >= SECOND) tick(Global.getSector(), now);
      }
    } catch (Throwable failure) {
      failure.printStackTrace();
      System.exit(2);
    }
  }

  public static void beforeAdvance() throws IllegalAccessException {
    if (flying) fast.setBoolean(campaign, true);
    if (BenchAgent.STAGES) Stages.beforeStep();
    advanceStart = System.nanoTime();
  }

  public static void afterAdvance() {
    advance += System.nanoTime() - advanceStart;
    if (BenchAgent.STAGES) Stages.afterStep();
  }

  private static void tick(SectorAPI sector, long now) throws Exception {
    var fleet = sector.getPlayerFleet();
    var ui = sector.getCampaignUI();
    if (!flying) {
      var notice = ui.getCurrentInteractionDialog();
      if (notice != null && notice.getPlugin().getClass().getName()
          .equals("org.widehorizons.ui.dialog.WHWarnSystemCountAtStartDialog$1")) {
        notice.getPlugin().optionSelected("OK", "ok");
        return;
      }
      if (Global.getSettings().getFloat("campaignSpeedupMult") != 2f)
        throw new IllegalStateException("Expected 2x campaign speed");
      float best = Float.POSITIVE_INFINITY;
      for (var entity : fleet.getStarSystem().getJumpPoints()) {
        if (!(entity instanceof JumpPointAPI point)) continue;
        float distance = com.fs.starfarer.api.util.Misc.getDistance(point.getLocation(), fleet.getLocation());
        for (var candidate : point.getDestinations()) {
          if (candidate.getDestination().isInHyperspace() && distance < best) {
            gate = point;
            destination = candidate;
            best = distance;
          }
        }
      }
      if (gate == null) throw new IllegalStateException("No exit to hyperspace");
      System.out.println("Flying to " + gate.getName() + " id=" + gate.getId() + " distance=" + best);
      var help = sector.getClass().getMethod("getCampaignHelp").invoke(sector);
      help.getClass().getMethod("setEnabled", boolean.class).invoke(help, false);
      fleet.setInteractionTarget(null);
      if (NO_ENGAGING) fleet.setNoEngaging(Float.MAX_VALUE);
      sector.setPaused(false);
      flying = true;
      if (Boolean.getBoolean("bench.profile")) {
        recording = new Recording(Configuration.getConfiguration("profile"));
      }
      String target = System.getProperty("bench.crossover");
      String fixed = System.getProperty("bench.fixedArm");
      if (PLACEBO && target != null) throw new IllegalStateException("Control cannot load a treatment");
      if ((Boolean.getBoolean("bench.paired") && !PLACEBO || fixed != null) && target == null)
        throw new IllegalStateException("Probe did not register a switch");
      if (target != null) {
        treatment = Class.forName(target).getField("benchUseCandidate");
        if (treatment.getType() != boolean.class || !java.lang.reflect.Modifier.isStatic(treatment.getModifiers())
            || !java.lang.reflect.Modifier.isVolatile(treatment.getModifiers()))
          throw new IllegalStateException("Expected a static volatile boolean experiment switch");
        if (fixed != null) {
          if (!fixed.equals("A") && !fixed.equals("B")) throw new IllegalArgumentException(fixed);
          setArm(fixed.charAt(0));
          treatment = null;
        } else if (LENGTH != 60 * SECOND) throw new IllegalStateException("Crossover requires 60 seconds");
      }
    }
    if (sector.isPaused() || ui.isShowingDialog() || ui.isShowingMenu()) {
      var type = campaign.getClass().getDeclaredField("dialogType");
      type.setAccessible(true);
      var dialog = ui.getCurrentInteractionDialog();
      throw new IllegalStateException("Scenario interrupted, paused=" + sector.isPaused() + " dialog="
          + ui.isShowingDialog() + " type=" + type.get(campaign) + " interaction="
          + (dialog == null ? null : dialog.getPlugin()) + " elapsed=" + (now - first) / 1e9);
    }
    if (!jumping) {
      var target = gate.getLocation();
      fleet.setMoveDestination(target.x, target.y);
      if (com.fs.starfarer.api.util.Misc.getDistance(target, fleet.getLocation()) <= gate.getRadius()
          + fleet.getRadius()) {
        jumping = true;
        System.out.println("Jump to " + destination.getDestination().getLocation());
        sector.doHyperspaceTransition(fleet, gate, destination);
      }
      return;
    }
    if (ready == 0) {
      if (!fleet.isInHyperspace() || fleet.isInHyperspaceTransition()) return;
      // The jump can replace the player's no-combat timer. Renew it before sampling.
      if (NO_ENGAGING) fleet.setNoEngaging(Float.MAX_VALUE);
      holdX = fleet.getLocation().x;
      holdY = fleet.getLocation().y;
      System.out.println("Hyperspace at " + fleet.getLocation());
      ready = System.nanoTime();
    }
    if (!fleet.isInHyperspace() || fleet.isInHyperspaceTransition() || !ui.isFastForward())
      throw new IllegalStateException("Left 2x hyperspace");
    var position = fleet.getLocation();
    if (STATIONARY) {
      fleet.setMoveDestination(holdX, holdY);
      fleet.setVelocity(0, 0);
      fleet.setLocation(holdX, holdY);
    } else {
      fleet.setMoveDestination(position.x, position.y + 50000f);
    }
    if (now < ready + WARM) return;
    if (!Display.isActive() || !Display.isVisible()) throw new IllegalStateException("Window lost focus");
    long cpu = THREADS.getCurrentThreadCpuTime();
    long bytes = THREADS.getThreadAllocatedBytes(Thread.currentThread().getId());
    if (cpu < 0 || bytes < 0) throw new IllegalStateException("Missing thread metrics");
    if (start == 0) {
      if (!BenchAgent.routeInstrumented) throw new IllegalStateException("AoTD picker not instrumented");
      zoom = ui.getZoomFactor();
      fromY = fleet.getLocation().y;
      gameTime = sector.getClock().getTimestamp();
      lastPicks = BenchAgent.picks.get();
      lastPickNs = BenchAgent.pickNs.get();
      Files.writeString(OUT.resolve("scene.txt"),
          Display.getWidth() + "x" + Display.getHeight() + " zoom=" + zoom + " gate=" + gate.getId()
              + " noEngaging=" + NO_ENGAGING + " location="
              + fleet.getLocation() + " thread=" + Thread.currentThread().getName());
      if (CENSUS) Census.start(sector);
      if (BenchAgent.STAGES) Stages.begin(sector.getHyperspace(), CAPACITY);
      if (BenchAgent.COUNTS) Counts.begin(CAPACITY);
      if (recording != null) recording.start();
      if (GC_LOG) startUptime = ManagementFactory.getRuntimeMXBean().getUptime();
      firstCollections = gcTotal(false);
      firstGcMs = gcTotal(true);
      cpu = THREADS.getCurrentThreadCpuTime();
      bytes = THREADS.getThreadAllocatedBytes(Thread.currentThread().getId());
      start = now = System.nanoTime();
    } else {
      if (zoom != ui.getZoomFactor() || advance <= 0) throw new IllegalStateException("Zoom or frame changed");
      frameNs[frames] = now - previous;
      advanceNs[frames] = advance;
      cpuNs[frames] = cpu - lastCpu;
      allocated[frames] = bytes - lastBytes;
      posX[frames] = position.x;
      posY[frames] = position.y;
      if (BenchAgent.STAGES) Stages.next(frames);
      if (BenchAgent.COUNTS) Counts.next(frames);
      frames++;
      if (now - start >= LENGTH) finish(sector);
    }
    if (treatment != null) {
      int next = (int) ((now - start) / BLOCK_NS);
      if (next != block) {
        setArm(arm(next));
        block = next;
      }
    }
    previous = now;
    lastCpu = cpu;
    lastBytes = bytes;
    advance = 0;
  }

  private static void setArm(char arm) throws IllegalAccessException {
    boolean enabled = arm == 'B';
    treatment.setBoolean(null, enabled);
    if (treatment.getBoolean(null) != enabled) throw new IllegalStateException("Experiment switch failed");
  }

  private static char arm(int index) {
    char normal = index < 6 ? (index % 2 == 0 ? 'A' : 'B') : ORDER.charAt((index - 6) % ORDER.length());
    return (normal == 'B') ^ INVERT ? 'B' : 'A';
  }

  private static void finish(SectorAPI sector) throws Exception {
    long endUptime = GC_LOG ? ManagementFactory.getRuntimeMXBean().getUptime() : 0;
    long collections = gcTotal(false) - firstCollections;
    long gcMs = gcTotal(true) - firstGcMs;
    long picks = BenchAgent.picks.get() - lastPicks;
    double pickMs = (BenchAgent.pickNs.get() - lastPickNs) / 1e6;
    float days = sector.getClock().getElapsedDaysSince(gameTime);
    float north = sector.getPlayerFleet().getLocation().y - fromY;
    if (!(days > 0 && (STATIONARY ? north == 0 : north > 0)))
      throw new IllegalStateException("Campaign clock or flight stopped");
    if (recording != null) {
      recording.stop();
      recording.dump(OUT.resolve("profile.jfr"));
      recording.close();
    }
    try (var writer = Files.newBufferedWriter(OUT.resolve("frames.csv"))) {
      writer.write("frame_ns,advance_ns,thread_cpu_ns,thread_bytes,x,y\n");
      for (int i = 0; i < frames; i++) {
        writer.write(frameNs[i] + "," + advanceNs[i] + "," + cpuNs[i] + "," + allocated[i] + "," + posX[i] + ","
            + posY[i] + "\n");
      }
    }
    if (BenchAgent.STAGES) Stages.finish(OUT, frames);
    if (BenchAgent.COUNTS) Counts.finish(OUT, frames);
    if (CENSUS) Census.finish(sector, OUT);
    if (treatment != null || PLACEBO) {
      try (var writer = Files.newBufferedWriter(OUT.resolve("crossover.csv"))) {
        writer.write("frame,block,arm,steady\n");
        long elapsed = 0;
        for (int i = 0; i < frames; i++) {
          int index = (int) (elapsed / BLOCK_NS);
          boolean steady =
              index >= 6 && elapsed % BLOCK_NS >= SECOND / 4 && elapsed + frameNs[i] <= (index + 1) * BLOCK_NS;
          writer.write(i + "," + index + "," + arm(index) + "," + steady + "\n");
          elapsed += frameNs[i];
        }
      }
    }
    if (GC_LOG) Files.writeString(OUT.resolve("uptime.txt"), startUptime + " " + endUptime);
    Files.writeString(OUT.resolve("activity.json"),
        "{\"picks\":" + picks + ",\"pick_ms\":" + pickMs + ",\"days\":" + days + ",\"north\":" + north
            + ",\"gc_collections\":" + collections + ",\"gc_ms\":" + gcMs + "}");
    System.exit(0);
  }
}
