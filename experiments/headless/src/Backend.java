import com.starsector.prepatcher.headless.core.InputQueries;
import com.starsector.prepatcher.headless.compat.AutofitIndex;
import com.starsector.prepatcher.headless.compat.CampaignEuropa;
import com.starsector.prepatcher.headless.core.CodexLinks;
import com.starsector.prepatcher.headless.core.FacingGuard;
import com.starsector.prepatcher.headless.core.HostilitySums;
import com.starsector.prepatcher.headless.core.RelationKeys;
import com.starsector.prepatcher.headless.core.Spreadsheet;
import com.starsector.prepatcher.headless.core.ContrailProbe;
import com.starsector.prepatcher.headless.compat.ProjectileProbe;
import com.starsector.prepatcher.headless.compat.ScopedLookup;
import com.starsector.prepatcher.headless.core.InitPaths;
import com.starsector.prepatcher.headless.core.CollisionProbe;
import com.starsector.prepatcher.headless.core.EnabledModIndex;
import com.starsector.prepatcher.headless.core.SpecSource;
import com.starsector.prepatcher.headless.core.IdentityRemoval;
import com.starsector.prepatcher.headless.core.WeaponListeners;
import com.starsector.prepatcher.headless.core.LazyRay;
import com.starsector.prepatcher.headless.compat.ModDevices;
import com.starsector.prepatcher.headless.compat.NoGpuBoxUtil;
import com.starsector.prepatcher.headless.core.StartupDevice;
import com.starsector.prepatcher.headless.core.PluginOrder;
import com.starsector.prepatcher.headless.compat.BattleStatics;
import com.starsector.prepatcher.headless.compat.InputClockHooks;
import com.starsector.prepatcher.headless.compat.DamageTrackers;
import com.starsector.prepatcher.headless.compat.MagicWeave;
import java.lang.instrument.*;
import java.security.ProtectionDomain;
import probe.RunPhase;

/** RC10-only transformer order. The regular Prepatcher agent is still installed by the launcher. */
public final class Backend implements ClassFileTransformer {
  static Instrumentation inst;
  static final java.util.Set<String> magicQueues = new java.util.concurrent.ConcurrentSkipListSet<>();
  private static volatile Throwable failure;
  private static final boolean COMBAT = "combat".equals(System.getProperty("mode")) || Boolean.getBoolean("encounter");
  private static final boolean SPEC_SOURCE = Boolean.getBoolean("specSource");
  private static final boolean MOD_INDEX = COMBAT && Boolean.getBoolean("modIndex");
  private static final boolean GRID = COMBAT && Boolean.getBoolean("gridSnapshot");
  private static final boolean RAY_CELLS = COMBAT && Boolean.getBoolean("rayCells");
  private static final boolean IDENTITY_REMOVAL = COMBAT && Boolean.getBoolean("identityRemoval");
  private static final boolean RANGE_SNAPSHOTS = COMBAT && Boolean.getBoolean("rangeSnapshots");
  private static final boolean RELATION_KEYS =
      "campaign".equals(System.getProperty("mode")) && Boolean.getBoolean("relationKeys");
  private static final boolean CODEX =
      "campaign".equals(System.getProperty("mode")) && !"off".equals(System.getProperty("codexLinks", "off"));
  private static final boolean EF_STATION =
      "campaign".equals(System.getProperty("mode")) && Boolean.getBoolean("efStationKey");
  private static final boolean HOSTILITY =
      "campaign".equals(System.getProperty("mode")) && !"off".equals(System.getProperty("hostility", "off"));
  private static final boolean DEMAND_SOURCES =
      "campaign".equals(System.getProperty("mode")) && Boolean.getBoolean("demandSources");
  static final boolean NO_STUBS = Boolean.getBoolean("noStubs");
  interface Diagnostics {
    byte[] apply(String name, byte[] input);
    void verify();
    void report();
  }
  static Diagnostics diagnostics;

  public static void premain(String variant, Instrumentation instrumentation) throws Exception {
    register(variant, instrumentation, null);
  }

  static void register(String variant, Instrumentation instrumentation, Diagnostics device) throws Exception {
    if (NO_STUBS != (device == null)) throw new IllegalStateException("Wrong device profile");
    if (variant != null || inst != null) throw new IllegalStateException("Duplicate headless backend");
    diagnostics = device;
    inst = instrumentation;
    if ("campaign".equals(System.getProperty("mode"))) {
      if (HOSTILITY) HostilityProbe.start();
      if (Boolean.getBoolean("dmodIndex")) DmodIndex.register(inst);
      CampaignTicks.register(inst);
      OrbitPlacement.register(inst);
      inst.addTransformer(new AutofitIndex());
    }
    if (COMBAT) {
      if (Boolean.getBoolean("projectileScan")) ProjectileProbe.register(inst);
      if (System.getProperty("nextSeeds") != null) BattleStatics.register(inst);
      InputClockHooks.register(inst);
      ContrailProbe.register(inst);
    }
    inst.addTransformer(new CombatAdapters());
    DamageTrackers.register(inst);
    boolean scoped = Boolean.getBoolean("scopedLookup");
    InitPaths.register(inst, scoped ? ScopedLookup.class.describeConstable().orElseThrow() : null,
        Boolean.getBoolean("controlMounts"), Boolean.getBoolean("mountOwners"), true);
    if (scoped) ScopedLookup.register(inst, Boolean.getBoolean("suffixMisses"));
    Spreadsheet.register(inst, Boolean.getBoolean("controlScratch"), Boolean.getBoolean("literalCR"), true);
    inst.addTransformer(new Backend());
    if (Boolean.getBoolean("cpuTextures")) {
      CpuTexture.register(inst);
      BootGraphics.register(inst);
    }
    boolean contours = Boolean.getBoolean("contours");
    if (contours || RAY_CELLS) CollisionProbe.install(inst, contours, RAY_CELLS);
  }

  // JVM class loading may proceed after a transformation exception. Never accept such a run.
  static void check() {
    if (failure != null) throw new IllegalStateException("Headless adapter failed", failure);
    if (SPEC_SOURCE && !SpecSource.installed()) throw new IllegalStateException("Missing SpecStore source filter");
    if (MOD_INDEX && !EnabledModIndex.installed()) throw new IllegalStateException("Missing ModManager lookup hook");
    if (GRID && "after".equals(RunPhase.current) && !GridSnapshot.installed)
      throw new IllegalStateException("Missing grid snapshot hook");
    if (RAY_CELLS && "after".equals(RunPhase.current)) CollisionProbe.rays();
    if (IDENTITY_REMOVAL && "after".equals(RunPhase.current) && !IdentityRemoval.installed())
      throw new IllegalStateException("Missing identity removal hook");
    if (RANGE_SNAPSHOTS && "after".equals(RunPhase.current) && !WeaponListeners.installed())
      throw new IllegalStateException("Missing weapon range queries");
    if (RELATION_KEYS && "after".equals(RunPhase.current) && !RelationKeys.installed())
      throw new IllegalStateException("Missing faction relation lookup hook");
    if (CODEX && "after".equals(RunPhase.current) && !CodexLinks.installed())
      throw new IllegalStateException("Missing Codex links hook");
    if (DEMAND_SOURCES && "after".equals(RunPhase.current)) DemandSources.report();
    if (NO_STUBS) InputQueries.check();
    FacingGuard.check(!"campaign".equals(System.getProperty("mode")));
    if (TickBoundary.failure != null) throw new IllegalStateException("Tick boundary failed", TickBoundary.failure);
    if (Boolean.getBoolean("cpuTextures")) {
      CpuTexture.requireInstalled();
      BootGraphics.requireInstalled();
    }
    if (Monitor.failure != null) throw new IllegalStateException("Render monitor failed", Monitor.failure);
    InitPaths.requireInstalled();
    Spreadsheet.requireInstalled();
    if (Boolean.getBoolean("scopedLookup")) ScopedLookup.report();
    CombatAdapters.report(false);
    if (!DirectImages.installed || !ResourceOrder.invoked) throw new IllegalStateException("Incomplete CPU loader");
    PluginOrder.check(Boolean.getBoolean("frPluginOrder"));
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null) return null;
    try {
      if (COMBAT) {
        var ordered = OrderProbe.apply(name, input);
        if (ordered != null) return ordered;
      }
      if (SPEC_SOURCE && SpecSource.TARGET.equals(name)) return SpecSource.apply(input);
      if (MOD_INDEX && EnabledModIndex.TARGET.equals(name)) {
        var result = EnabledModIndex.apply(input);
        System.out.println("[Probe] ModManager positive ID hints installed");
        return result;
      }
      if (GRID && GridSnapshot.TARGET.equals(name)) return GridSnapshot.apply(input);
      if (IDENTITY_REMOVAL && IdentityRemoval.REPO.equals(name)) {
        var result = IdentityRemoval.apply(input);
        System.out.println("[Probe] ObjectRepository identity removal installed");
        return result;
      }
      if (RANGE_SNAPSHOTS && WeaponListeners.UTIL.equals(name)) {
        var result = WeaponListeners.utility(input);
        System.out.println("[Probe] Weapon range listener snapshots installed");
        return result;
      }
      if (RELATION_KEYS && RelationKeys.TARGET.equals(name)) {
        var result = RelationKeys.apply(input);
        System.out.println("[Probe] FactionManager relation lookup keys installed");
        return result;
      }
      if (CODEX && CodexLinks.TARGET.equals(name))
        return CodexLinks.apply(input, java.lang.constant.ClassDesc.of("CodexProbe"));
      if (EF_STATION && CampaignEuropa.TARGET.equals(name)) return CampaignEuropa.apply(loader, input);
      if (HOSTILITY && HostilitySums.AGGREGATE.equals(name)) return HostilitySums.aggregate(input);
      if (HOSTILITY && HostilitySums.RELATION.equals(name)) return HostilitySums.relations(input);
      if (DEMAND_SOURCES && DemandSources.DATA.equals(name)) DemandSources.observe(loader, input);
      if (DEMAND_SOURCES && DemandSources.EVENT.equals(name)) return DemandSources.apply(loader, input);
      if (LazyRay.TARGET.equals(name)) {
        byte[] out = LazyRay.apply(name, input);
        System.out.println("[Probe] LazyRay installed");
        return out;
      }
      if (StartupDevice.RESOURCES.equals(name) && !Boolean.getBoolean("cpuTextures"))
        return StartupDevice.omitLoadingScreen(input);
      if (DirectImages.TARGET.equals(name)) return DirectImages.apply(input);
      if (FacingGuard.SHIP.equals(name)) {
        var guarded = FacingGuard.apply(input);
        return FacingTrace.ENABLED ? FacingTrace.apply(guarded, false) : guarded;
      }
      if (FacingTrace.ENABLED && FacingTrace.BASE.equals(name)) return FacingTrace.apply(input, true);
      byte[] magic = MagicWeave.apply(name, input);
      if (magic != null) {
        magicQueues.add(name);
        return magic;
      }
      byte[] boundary = TickBoundary.apply(name, input);
      if (boundary != null) return boundary;
      // The control loader omits BootGraphics but also runs without an OpenGL context.
      if (ModDevices.BOX.equals(name) && !Boolean.getBoolean("cpuTextures")) {
        byte[] out = NoGpuBoxUtil.apply(input);
        BootGraphics.boxInstalled();
        return out;
      }
      if (NO_STUBS) return CoreTimer.apply(name, input);
      return diagnostics.apply(name, input);
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      failure.printStackTrace();
      return null;
    }
  }
}
