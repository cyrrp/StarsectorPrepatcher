import com.starsector.prepatcher.headless.compat.AutofitIndex;
import com.starsector.prepatcher.headless.compat.CampaignModDevices;
import com.starsector.prepatcher.headless.compat.CampaignTrade;
import com.starsector.prepatcher.headless.compat.ModAgent;
import com.starsector.prepatcher.headless.compat.ModCallbacks;
import com.starsector.prepatcher.headless.compat.ProjectileProbe;
import com.starsector.prepatcher.headless.compat.ScopedLookup;
import com.starsector.prepatcher.headless.core.CodexLinks;
import com.starsector.prepatcher.headless.core.CollisionProbe;
import com.starsector.prepatcher.headless.core.ContrailProbe;
import com.starsector.prepatcher.headless.core.EnabledModIndex;
import com.starsector.prepatcher.headless.core.FacingGuard;
import com.starsector.prepatcher.headless.core.HeadlessAgent;
import com.starsector.prepatcher.headless.core.IdentityRemoval;
import com.starsector.prepatcher.headless.core.InitPaths;
import com.starsector.prepatcher.headless.core.LazyRay;
import com.starsector.prepatcher.headless.core.PluginOrder;
import com.starsector.prepatcher.headless.core.RelationKeys;
import com.starsector.prepatcher.headless.core.ShipRegistration;
import com.starsector.prepatcher.headless.core.SpecSource;
import com.starsector.prepatcher.headless.core.Spreadsheet;
import com.starsector.prepatcher.headless.core.StartupDevice;
import com.starsector.prepatcher.headless.core.WeaponListeners;
import java.lang.constant.ClassDesc;
import java.lang.instrument.Instrumentation;
import probe.RunPhase;

/** Diagnostic bindings for the library agent. Installed before Prepatcher. */
public final class Backend extends ModAgent {
  static Instrumentation inst;
  static final java.util.Set<String> magicQueues = new java.util.concurrent.ConcurrentSkipListSet<>();
  private static final boolean CAMPAIGN = "campaign".equals(System.getProperty("mode"));
  private static final boolean COMBAT = "combat".equals(System.getProperty("mode")) || Boolean.getBoolean("encounter");
  private static final boolean GRID = COMBAT && Boolean.getBoolean("gridSnapshot");
  private static final boolean RAY_CELLS = COMBAT && Boolean.getBoolean("rayCells");
  private static final boolean DEMAND_SOURCES = CAMPAIGN && Boolean.getBoolean("demandSources");
  static final boolean NO_STUBS = Boolean.getBoolean("noStubs");
  interface Diagnostics {
    byte[] apply(String name, byte[] input);
    void verify();
    void report();
  }
  static Diagnostics diagnostics;

  private Backend() {
    combat = COMBAT;
    if (Boolean.getBoolean("patchlibClasses")) option("patchlib-classes");
    series = combat && System.getProperty("nextSeeds") != null;
    if (combat && Boolean.getBoolean("projectileScan")) projectiles = new ProjectileProbe();
    omitHud = Boolean.getBoolean("noHudChecks");
    audit = Backend::record;
    originalDevice = NO_STUBS;
    cpuTextures = Boolean.getBoolean("cpuTextures");
    priorityOwner = ResourceOrder.class.describeConstable().orElseThrow();
    frPluginOrder = Boolean.getBoolean("frPluginOrder");
    specSource = Boolean.getBoolean("specSource");
    modIndex = COMBAT && Boolean.getBoolean("modIndex");
    identityRemoval = COMBAT && Boolean.getBoolean("identityRemoval");
    rangeSnapshots = COMBAT && Boolean.getBoolean("rangeSnapshots");
    relationKeys = CAMPAIGN && Boolean.getBoolean("relationKeys");
    codexLinks = CAMPAIGN && !"off".equals(System.getProperty("codexLinks", "off"));
    if (codexLinks) codexProbe = ClassDesc.of("CodexProbe");
    hostility = CAMPAIGN && !"off".equals(System.getProperty("hostility", "off"));
  }

  public static void premain(String variant, Instrumentation instrumentation) {
    register(variant, instrumentation, null);
  }

  static void register(String variant, Instrumentation instrumentation, Diagnostics device) {
    if (NO_STUBS != (device == null)) throw new IllegalStateException("Wrong device profile");
    if (variant != null || inst != null) throw new IllegalStateException("Duplicate headless backend");
    diagnostics = device;
    inst = instrumentation;
    HeadlessAgent.install(CAMPAIGN ? (COMBAT ? "campaign,encounters" : "campaign") : null, inst, new Backend());
  }

  @Override
  protected void prepare(Instrumentation inst) {
    if (CAMPAIGN) {
      if (hostility) HostilityProbe.start();
      if (Boolean.getBoolean("dmodIndex")) DmodIndex.register(inst);
      CampaignTicks.register(inst);
      OrbitPlacement.register(inst);
    }
    if (cpuTextures) CpuTexture.select();
  }

  @Override
  protected void installAssets(Instrumentation inst) {
    boolean scoped = Boolean.getBoolean("scopedLookup");
    InitPaths.register(inst, scoped ? ScopedLookup.class.describeConstable().orElseThrow() : null,
        Boolean.getBoolean("controlMounts"), Boolean.getBoolean("mountOwners"), true);
    if (scoped) ScopedLookup.register(inst, Boolean.getBoolean("suffixMisses"));
    if (CAMPAIGN) inst.addTransformer(new AutofitIndex());
    Spreadsheet.register(inst, Boolean.getBoolean("controlScratch"), Boolean.getBoolean("literalCR"), true);
    if (combat) ContrailProbe.register(inst);
  }

  @Override
  protected CampaignTrade trade() {
    if (!Boolean.getBoolean("worldStreams")) return null;
    return Boolean.getBoolean("traceCallers") ? new CampaignTradeInputs() : super.trade();
  }

  @Override
  protected void installQueries(Instrumentation inst) {
    boolean contours = Boolean.getBoolean("contours");
    if (contours || RAY_CELLS) CollisionProbe.install(inst, contours, RAY_CELLS);
  }

  static void check() {
    HeadlessAgent.check();
  }

  @Override
  protected void check(boolean indexedAssets) {
    checkClassFiles();
    if (specSource && !SpecSource.installed()) throw new IllegalStateException("Missing SpecStore source filter");
    if (modIndex && !EnabledModIndex.installed()) throw new IllegalStateException("Missing ModManager lookup hook");
    if (GRID && "after".equals(RunPhase.current) && !GridSnapshot.installed)
      throw new IllegalStateException("Missing grid snapshot hook");
    if (RAY_CELLS && "after".equals(RunPhase.current)) CollisionProbe.rays();
    if (identityRemoval && "after".equals(RunPhase.current) && !IdentityRemoval.installed())
      throw new IllegalStateException("Missing identity removal hook");
    if (rangeSnapshots && "after".equals(RunPhase.current) && !WeaponListeners.installed())
      throw new IllegalStateException("Missing weapon range queries");
    if (relationKeys && "after".equals(RunPhase.current) && !RelationKeys.installed())
      throw new IllegalStateException("Missing faction relation lookup hook");
    if (codexLinks && "after".equals(RunPhase.current) && !CodexLinks.installed())
      throw new IllegalStateException("Missing Codex links hook");
    if (DEMAND_SOURCES && "after".equals(RunPhase.current)) DemandSources.report();
    if (!CAMPAIGN) FacingGuard.check(true);
    if (cpuTextures) {
      CpuTexture.requireInstalled();
      BootGraphics.requireInstalled();
    }
    if (Monitor.failure != null) throw new IllegalStateException("Render monitor failed", Monitor.failure);
    InitPaths.requireInstalled();
    Spreadsheet.requireInstalled();
    if (Boolean.getBoolean("scopedLookup")) ScopedLookup.report();
    CombatAdapters.report(false);
    if (!ImagePrefetch.installed || !ResourceOrder.invoked) throw new IllegalStateException("Incomplete CPU loader");
    PluginOrder.check(frPluginOrder);
  }

  @Override
  protected byte[] order(String name, byte[] input) {
    return COMBAT ? OrderProbe.apply(name, input) : null;
  }

  @Override
  protected byte[] images(byte[] input) {
    return ImagePrefetch.apply(input);
  }

  @Override
  protected byte[] textures(byte[] input) {
    return CpuTexture.install(input);
  }

  @Override
  protected byte[] core(ClassLoader loader, String name, byte[] input) {
    if (CAMPAIGN && combat && !originalDevice && StartupDevice.GRID.equals(name))
      return StartupDevice.apply(name, input);
    if (GRID && GridSnapshot.TARGET.equals(name)) return GridSnapshot.apply(input);
    if (DEMAND_SOURCES && DemandSources.DATA.equals(name)) DemandSources.observe(loader, input);
    if (DEMAND_SOURCES && DemandSources.EVENT.equals(name)) return DemandSources.apply(loader, input);
    if (FacingTrace.ENABLED && FacingTrace.BASE.equals(name)) return FacingTrace.apply(input, true);
    var out = super.core(loader, name, input);
    if (out == null) return NO_STUBS ? null : diagnostics.apply(name, input);
    switch (name) {
      case EnabledModIndex.TARGET -> System.out.println("[Probe] ModManager positive ID hints installed");
      case IdentityRemoval.REPO -> System.out.println("[Probe] ObjectRepository identity removal installed");
      case WeaponListeners.UTIL -> System.out.println("[Probe] Weapon range listener snapshots installed");
      case RelationKeys.TARGET -> System.out.println("[Probe] FactionManager relation lookup keys installed");
      case LazyRay.TARGET -> System.out.println("[Probe] LazyRay installed");
      case StartupDevice.RESOURCES, StartupDevice.BATCH -> {
        if (cpuTextures) BootGraphics.record(name);
      }
      case ShipRegistration.TARGET -> {
        return TickBoundary.afterRegistration(out);
      }
      case FacingGuard.SHIP -> {
        if (FacingTrace.ENABLED) return FacingTrace.apply(out, false);
      }
      default -> {
        if (NO_STUBS && StartupDevice.TIMERS.contains(name)) CoreTimer.record(name);
      }
    }
    return out;
  }

  private static void record(ModCallbacks kind, String name) {
    switch (kind) {
      case CAMPAIGN -> {
        switch (name) {
          case CampaignModDevices.SHADER -> System.out.println("[Campaign] CPG shader source only");
          case CampaignModDevices.SENSORS ->
            System.out.println("[Campaign] Mnemonic Sensors contact tracking without compass drawing");
          case CampaignModDevices.CLOCK -> System.out.println("[Campaign] QoL wall clock display detached");
          default -> {
            if (CampaignModDevices.BUFFERS.containsKey(name))
              System.out.println("[Campaign] optional render buffers in " + name);
          }
        }
      }
      case MAGIC -> magicQueues.add(name);
      case HUD -> System.out.println("[Probe] disabled MagicUI status bar in " + name);
      case DEVICE -> BootGraphics.record(name);
      case BOX -> BootGraphics.boxInstalled();
      default -> CombatAdapters.record(kind, name);
    }
  }
}
