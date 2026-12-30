import com.starsector.prepatcher.headless.core.InputQueries;
import com.starsector.prepatcher.headless.compat.AutofitIndex;
import com.starsector.prepatcher.headless.core.DebrisEvents;
import com.starsector.prepatcher.headless.core.TextureCapture;
import com.starsector.prepatcher.headless.compat.DamageProbe;
import com.starsector.prepatcher.headless.compat.ScopedLookup;
import com.starsector.prepatcher.headless.core.MountIndex;
import com.starsector.prepatcher.headless.core.ScriptHierarchy;
import probe.RunPhase;
import com.starsector.prepatcher.headless.compat.InputClockHooks;
import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.PluginOrder;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.api.*;
import java.util.*;
import java.nio.file.*;


/** Probe for the RC10 Linux installation. Runs in a disposable tree only. */
public class Boot {
  static final String scenario = System.getProperty("scenario", "combat");
  static int steps = Integer.getInteger("steps", 180);
  static void boot() throws Exception {
    try (var catalog = ImagePrefetch.catalog()) {
      load(configure());
      if (catalog != null) {
        if ("write".equals(System.getProperty("imageCatalog"))) catalog.save(Path.of("../image-catalog.bin"));
        System.out.printf("[Probe] catalog entries=%d hits=%d%n", catalog.size(), catalog.hits());
      }
    }
  }

  static GameResources configure() throws Exception {
    var resources = GameResources.configure(Files.readAllLines(Path.of("../order.txt")), Boot::scripts);
    System.out.println("[Probe] viewport and framebuffer 1024x768 at 1x");
    System.out.println("VFS OK");
    return resources;
  }

  private static void scripts(List<ModSpecAPI> mods, List<String> jars) throws Exception {
    System.out.println("[Probe] loaded mods " + mods.size());
    try (var table = Files.newBufferedWriter(Path.of(System.getProperty("java.io.tmpdir"), "loaded-mods.tsv"))) {
      for (var mod : mods) {
        table.write(String.join("\t", mod.getId(), mod.getDirName(), mod.getVersion(), mod.getModPluginClassName(),
            String.join("|", mod.getJars())));
        table.newLine();
      }
    }
    recordJars(jars);
    if (scenario.equals("campaign") && !Boolean.getBoolean("encounter")) ScriptHierarchy.resources(jars);
    else SimulationRandom.resources(jars);
  }

  static void load(GameResources resources) throws Exception {
    try {
      resources.load(scenario.equals("campaign"));
    } finally {
      // Failed startup may not reach L's normal end-of-queue call.
      ScopedLookup.finishLoading();
      ImagePrefetch.stop();
    }
    System.out.println("[Probe] loaderDone");
    if (PluginOrder.queued() >= 0)
      System.out.printf("[Probe] FR plugin order queued=%d plugins=%d%n", PluginOrder.queued(), PluginOrder.registered());
    if (Boolean.getBoolean("tracePluginOrder")) recordPlugins();
    System.out.printf("[Probe] hulls=%d plugins=%d variants=%d%n", Global.getSettings().getAllShipHullSpecs().size(),
        ModManager.getInstance().getEnabledModPlugins().size(), Global.getSettings().getAllVariantIds().size());
  }

  private static void recordPlugins() throws ReflectiveOperationException {
    var registry = (com.fs.util.container.repo.ObjectRepository) Class
        .forName("com.fs.starfarer.loading.scripts.ScriptStore").getMethod("super").invoke(null);
    // Reading an absent list installs it. Avoid doing that for an empty registry.
    var plugins = registry.getForFastContains().isEmpty() ? new Object[0] : registry.toArray();
    System.out.println("[PluginOrder] size=" + plugins.length);
    for (var plugin : plugins) System.out.println("[Plugin] " + plugin.getClass().getName());
  }

  // Enumerate the actual ScriptStore paths inside the isolated tree, including case aliases.
  private static void recordJars(List<String> jars) throws Exception {
    var digest = java.security.MessageDigest.getInstance("SHA-256");
    try (var table = Files.newBufferedWriter(Path.of(System.getProperty("java.io.tmpdir"), "loaded-jars.tsv"))) {
      for (String path : jars) {
        try (var in = new java.security.DigestInputStream(Files.newInputStream(Path.of(path)), digest)) {
          in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        table.write(HexFormat.of().formatHex(digest.digest()) + "\t" + path);
        table.newLine();
      }
    }
  }

  public static void main(String[] args) {
    try {
      if (!Path.of("").toRealPath().equals(Path.of("/lab/set/starsector-core")))
        throw new IllegalStateException("Run the supplied run.py in its isolated environment");
      var route = System.getProperty("starsector.prepatcher.javaCompatibilityProfile");
      if (!"JAVA27_STANDARD".equals(route) || System.getProperty("fr.version") != null
          || Boot.class.getResource("/com/genir/renderer/Version.class") != null)
        throw new AssertionError("Unexpected route " + route);
      System.out.printf("[Probe] java=%s cpus=%d PP=%s route=%s%n", Runtime.version(),
          Runtime.getRuntime().availableProcessors(), System.getProperty("starsector.prepatcher.version"), route);
      DebrisEvents.register(Backend.inst);
      boolean campaign = scenario.equals("campaign");
      var owner = campaign ? CampaignRandom.register(Backend.inst) : null;
      if (!campaign || Boolean.getBoolean("encounter")) SimulationRandom.register(Backend.inst, owner);
      // The JVM invokes the retransform-capable group after all ordinary transformers.
      if (Backend.NO_STUBS)
        InputQueries.register(Backend.inst, Boolean.getBoolean("heldInput") ? java.lang.constant.ClassDesc.of("probe.HeldInput") : null);
      // Guard the final callback bodies, including wrappers introduced by Prepatcher.
      // The monitor never requests a retransformation.
      Backend.inst.addTransformer(new Monitor(), true);
      if (Backend.NO_STUBS) Backend.inst.addTransformer(new OriginalClasses(), true);
      long start = LoadTiming.begin();
      Thread loading = Thread.currentThread();
      Thread.ofPlatform().daemon().name("Loader-probe").start(() -> {
        try {
          while (!RunPhase.current.equals("after")) {
            Thread.sleep(20000);
            if (RunPhase.current.equals("after")) break;
            System.out.println(String.format(Locale.ROOT, "[Progress] %s %.1f s, %s", RunPhase.current,
                (System.nanoTime() - start) / 1e9, Arrays.stream(loading.getStackTrace()).limit(12)
                    .map(e -> e.getClassName() + "." + e.getMethodName()).toList()));
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      });
      boot();
      Backend.check();
      if (Boolean.getBoolean("liveView") && Boolean.getBoolean("captureTextures"))
        TextureCapture.publishLive(Path.of("../textures"));
      System.out.printf(Locale.ROOT, "[Probe] startupMs=%.1f%n", LoadTiming.mark("startup") / 1e6);
      if (scenario.equals("campaign")) {
        OrbitPlacement.prepare();
        int combatTicks = CampaignTicks.run(steps, Boolean.getBoolean("encounter") ? CombatEncounter::run : null);
        CombatAdapters.reportDrawing();
        OrbitPlacement.report();
        AutofitIndex.report();
        if (!"off".equals(System.getProperty("hostility", "off"))) HostilityProbe.finish();
        if (Boolean.getBoolean("dmodIndex")) DmodIndex.report();
        Monitor.report(combatTicks);
      } else {
        CombatRun.series(steps, scenario, Long.getLong("seed", 42L));
      }
      if (Boolean.getBoolean("captureTextures")) TextureCapture.export(Path.of("../textures"));
      if (!scenario.equals("campaign") || Boolean.getBoolean("encounter")) {
        SimulationRandom.reportArcs();
        InputClockHooks.report();
      }
      Backend.check();
      DamageProbe.splinter();
      if (!Backend.magicQueues.isEmpty())
        System.out.println("[Probe] MagicLib visual queues detached " + Backend.magicQueues);
      DamageProbe.trackers();
      CombatAdapters.report(scenario.equals("mixed"));
      CpuTexturePixels.report();
      if (Backend.NO_STUBS) {
        CoreTimer.check();
        OriginalClasses.check();
      } else Backend.diagnostics.verify();
      if (Arrays.stream(Backend.inst.getAllLoadedClasses())
          .anyMatch(c -> c.getName().startsWith("com.genir.renderer.")))
        throw new AssertionError("FR loaded");
      System.out.println("[Probe] FR loaded classes = 0");
      try (var maps = Files.lines(Path.of("/proc/self/maps"))) {
        var libs = maps
            .filter(line -> line
                .matches(".*(liblwjgl|libglfw|libGLX|libOpenGL|libGL\\.so|libEGL|libOSMesa|libGLdispatch|libopenal).*"))
            .toList();
        if (!libs.isEmpty()) throw new IllegalStateException("Native graphics libraries mapped: " + libs.getFirst());
      }
      System.out.println("[Probe] no native LWJGL/GL mappings at exit");
      MountIndex.report();
      if (!Backend.NO_STUBS) Backend.diagnostics.report();
      System.out.println("[Probe] PASS");
      System.exit(0);
    } catch (Throwable t) {
      t.printStackTrace();
      if (!Backend.NO_STUBS) Backend.diagnostics.report();
      System.exit(1);
    }
  }
}
