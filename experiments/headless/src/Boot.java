import probe.Counts;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.ui.FocusManagerAPI;
import com.fs.starfarer.loading.ResourceLoaderState;
import com.fs.state.AppDriver;
import java.util.*;
import java.nio.file.*;
import com.fs.starfarer.campaign.CampaignEngine;


/** Probe for the RC10 Linux installation. Runs in a disposable tree only. */
public class Boot {
  static final String scenario = System.getProperty("scenario", "combat");
  static int steps = Integer.getInteger("steps", 180);
  static void boot() throws Exception {
    configure().load();
  }

  static Resources configure() throws Exception {
    Class<?> files = Class.forName("com.fs.util.C");
    Object fs = files.getMethod("Object").invoke(null);
    files.getMethod("Õ00000").invoke(fs);
    files.getMethod("Õ00000", String.class).invoke(fs, "../starfarer.res/res");
    files.getMethod("Ò00000").invoke(fs);
    var manager = ModManager.getInstance();
    var mods = new ArrayList<>(manager.getEnabledMods());
    mods.sort(Comparator
        .comparing(m -> m.getSortString() == null || m.getSortString().isEmpty() ? m.getName() : m.getSortString()));
    List<String> ids = mods.stream().map(m -> m.getId()).toList();
    if (!ids.equals(Files.readAllLines(Path.of("../order.txt"))))
      throw new IllegalStateException("Mod IDs/order differ from the expected profile");
    System.out.println("[Probe] loaded mods " + mods.size());
    try (var table = Files.newBufferedWriter(Path.of(System.getProperty("java.io.tmpdir"), "loaded-mods.tsv"))) {
      for (var mod : mods) {
        table.write(String.join("\t", mod.getId(), mod.getDirName(), mod.getVersion(), mod.getModPluginClassName(),
            String.join("|", mod.getJars())));
        table.newLine();
      }
    }
    StarfarerSettings.class.getMethod("ÓO0000", boolean.class).invoke(null,
        mods.stream().anyMatch(m -> m.isTotalConversion()));
    @SuppressWarnings("unchecked") // RC10's mutable list of JAR paths, returned through reflection.
    var jars =
        (List<String>) Class.forName("com.fs.starfarer.loading.scripts.ScriptStore").getMethod("Ö00000").invoke(null);
    for (var m : mods.reversed()) {
      files.getMethod("o00000", String.class, boolean.class, Object.class).invoke(fs, m.getPath(), true, m);
      for (String jar : m.getJars()) jars.add(m.getPath() + "/" + jar);
    }
    recordJars(jars);
    if (scenario.equals("campaign") && !Boolean.getBoolean("encounter")) ScriptHierarchy.resources(jars);
    else SimulationRandom.resources(jars);
    Class<?> s = StarfarerSettings.class;
    s.getMethod("interface_Object").invoke(null);
    s.getMethod("while", boolean.class).invoke(null, false);
    Class.forName("com.fs.starfarer.String.oO0O").getMethod("Object", boolean.class).invoke(null, false);
    Global.setSettings((SettingsAPI) s.getMethod("new_super").invoke(null));
    Global.setFocusManager((FocusManagerAPI) Class.forName("com.fs.starfarer.ui.W").getMethod("o00000").invoke(null));
    s.getMethod("o00000", float.class, int.class).invoke(null, 1f, 0);
    // CombatMain sets both framebuffer dimensions and UI coordinates, even at scale 1.
    Object screen = s.getMethod("ÓÖ0000").invoke(null);
    screen.getClass().getMethod("Ò00000", int.class).invoke(screen, 1024);
    screen.getClass().getMethod("o00000", int.class).invoke(screen, 768);
    Class.forName("com.fs.starfarer.util.o0oO").getMethod("o00000", int.class, int.class).invoke(null, 1024, 768);
    screen.getClass().getMethod("Ø00000", float.class).invoke(screen, 1024f);
    screen.getClass().getMethod("return", float.class).invoke(screen, 768f);
    SettingsAPI settings = Global.getSettings();
    if (settings.getScreenWidth() != 1024 || settings.getScreenHeight() != 768
        || settings.getScreenWidthPixels() != 1024 || settings.getScreenHeightPixels() != 768
        || settings.getScreenScaleMult() != 1f)
      throw new IllegalStateException("Expected 1024x768 at 1x");
    System.out.println("[Probe] viewport and framebuffer 1024x768 at 1x");
    var sound = Class.forName("com.fs.starfarer.combat.CombatMain$3").getDeclaredConstructor();
    sound.setAccessible(true);
    Global.setSoundPlayer((SoundPlayerAPI) sound.newInstance());
    System.out.println("VFS OK");
    return new Resources(manager, mods.size() > 1);
  }

  record Resources(ModManager manager, boolean hasContent) {
    void load() throws Exception {
      Class.forName("com.fs.starfarer.F.B").getMethod("Object").invoke(null);
      // Avoid caching an empty faction manager before the spec store is ready.
      if (hasContent) Global.setFactory(new CampaignEngine());
      else if (!scenario.equals("campaign")) CampaignEngine.getInstance();
      try {
        new ResourceLoaderState().init(AppDriver.getInstance().getSession());
      } finally {
        // Failed startup may not reach L's normal end-of-queue call.
        ScopedLookup.finishLoading();
        ImagePrefetch.stop();
      }
      System.out.println("[Probe] loaderDone");
      if (Boolean.getBoolean("tracePluginOrder")) recordPlugins();

      if (hasContent) {
        var sector = CampaignEngine.getInstance();
        if (sector.getPlayerFaction() == null || Global.getFactory() != sector)
          throw new IllegalStateException("Incomplete campaign bootstrap");
      }
      System.out.printf("[Probe] hulls=%d plugins=%d variants=%d%n", Global.getSettings().getAllShipHullSpecs().size(),
          manager.getEnabledModPlugins().size(), Global.getSettings().getAllVariantIds().size());
    }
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
      if (scenario.equals("campaign")) {
        CampaignRandom.register(Backend.inst);
      }
      if (!scenario.equals("campaign") || Boolean.getBoolean("encounter")) {
        SwarmCompatibility.register(Backend.inst);
        SimulationRandom.register(Backend.inst);
        Backend.inst.addTransformer(new ArcGeometry(), SimulationRandom.ENCOUNTER);
      }
      // The JVM invokes the retransform-capable group after all ordinary transformers.
      if (Backend.NO_STUBS) Backend.inst.addTransformer(new InputPolling(Boolean.getBoolean("heldInput")), true);
      // Guard the final callback bodies, including wrappers introduced by Prepatcher.
      // The monitor never requests a retransformation.
      Backend.inst.addTransformer(new Monitor(), true);
      if (Backend.NO_STUBS) Backend.inst.addTransformer(new OriginalClasses(), true);
      long start = LoadTiming.begin();
      Thread loading = Thread.currentThread();
      Thread.ofPlatform().daemon().name("Loader-probe").start(() -> {
        try {
          while (!Counts.phase.equals("after")) {
            Thread.sleep(20000);
            if (Counts.phase.equals("after")) break;
            System.out.println(String.format(Locale.ROOT, "[Progress] %s %.1f s, %s", Counts.phase,
                (System.nanoTime() - start) / 1e9, Arrays.stream(loading.getStackTrace()).limit(12)
                    .map(e -> e.getClassName() + "." + e.getMethodName()).toList()));
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
        }
      });
      boot();
      Backend.check();
      TextureCapture.publishLive(Path.of("../textures"));
      System.out.printf(Locale.ROOT, "[Probe] startupMs=%.1f%n", LoadTiming.mark("startup") / 1e6);
      if (scenario.equals("campaign")) {
        OrbitPlacement.prepare();
        int combatTicks = CampaignTicks.run(steps, Boolean.getBoolean("encounter") ? CombatEncounter::run : null);
        Presentation.report();
        OrbitPlacement.report();
        AutofitIndex.report();
        if (!"off".equals(System.getProperty("hostility", "off"))) HostilitySums.finish();
        if (Boolean.getBoolean("dmodIndex")) DmodIndex.report();
        Monitor.report(combatTicks);
      } else {
        CombatRun.series(steps, scenario, Long.getLong("seed", 42L));
      }
      TextureCapture.export(Path.of("../textures"));
      if (!scenario.equals("campaign") || Boolean.getBoolean("encounter")) {
        SwarmCompatibility.report();
        ArcGeometry.report();
        InputClockHooks.report();
      }
      Backend.check();
      SplinterEvents.report();
      MagicEvents.report();
      StakeTick.report();
      VeritasTick.report();
      CombatAdapters.report(scenario.equals("mixed"));
      CpuTexturePixels.report();
      if (Backend.NO_STUBS) {
        CoreTimer.check();
        InputPolling.check();
        OriginalClasses.check();
      } else Counts.verify(Boolean.getBoolean("strictTick"), Boolean.getBoolean("cpuTextures"));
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
      if (!Backend.NO_STUBS) Counts.report();
      System.out.println("[Probe] PASS");
      System.exit(0);
    } catch (Throwable t) {
      t.printStackTrace();
      if (!Backend.NO_STUBS) Counts.report();
      System.exit(1);
    }
  }
}
