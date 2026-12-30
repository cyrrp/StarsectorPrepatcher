import java.lang.instrument.*;
import java.util.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import probe.Counts;

/** RC10-only transformer order. The regular Prepatcher agent is still installed by the launcher. */
public final class Backend implements ClassFileTransformer {
  static Instrumentation inst;
  private static volatile Throwable failure;
  private static final boolean COMBAT = "combat".equals(System.getProperty("mode")) || Boolean.getBoolean("encounter");
  private static final boolean MOD_INDEX = COMBAT && Boolean.getBoolean("modIndex");
  private static final boolean GRID = COMBAT && Boolean.getBoolean("gridSnapshot");
  private static final boolean RAY_CELLS = COMBAT && Boolean.getBoolean("rayCells");
  private static final boolean IDENTITY_REMOVAL = COMBAT && Boolean.getBoolean("identityRemoval");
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
  private final Map<String, byte[]> stubs = new HashMap<>();

  private Backend() throws java.io.IOException {
    for (String file : List.of("opengl/ContextCapabilities", "opengl/GLContext", "opengl/GL11", "opengl/GL13",
        "opengl/GL14", "opengl/GL15", "opengl/GL30", "opengl/GL20", "opengl/GL40", "opengl/Display",
        "opengl/SharedDrawable", "input/Keyboard", "input/Mouse", "input/Cursor", "Sys")) {
      String name = "org/lwjgl/" + file;
      stubs.put(name, Files.readAllBytes(Path.of("nullgl", name + ".class")));
    }
  }

  public static void premain(String variant, Instrumentation instrumentation) throws Exception {
    if (variant != null || inst != null) throw new IllegalStateException("Duplicate headless backend");
    inst = instrumentation;
    if ("campaign".equals(System.getProperty("mode"))) {
      if (HOSTILITY) HostilitySums.start();
      if (Boolean.getBoolean("dmodIndex")) DmodIndex.register(inst);
      CampaignTicks.register(inst);
      OrbitPlacement.register(inst);
      inst.addTransformer(new AutofitIndex());
    }
    if (COMBAT) {
      if (Boolean.getBoolean("projectileScan")) ProjectileScan.register(inst);
      BattleStatics.register(inst);
      InputClockHooks.register(inst);
      ContrailEvents.register(inst);
    }
    inst.addTransformer(new CombatAdapters());
    SplinterEvents.register(inst);
    MagicEvents.register(inst);
    StakeTick.register(inst);
    VeritasTick.register(inst);
    Solace.register(inst);
    Higgs.register(inst);
    // Diagnostics and immutable path lookup are disjoint methods of the same VFS.
    InitPaths.register(inst);
    inst.addTransformer(new MountIndex());
    if (Boolean.getBoolean("scopedLookup")) ScopedLookup.register(inst);
    Spreadsheet.register(inst);
    TextScratch.register(inst);
    inst.addTransformer(new Backend());
    Presentation.register(inst);
    if (Boolean.getBoolean("cpuTextures")) {
      CpuTexture.register(inst);
      BootGraphics.register(inst);
    }
    boolean contours = Boolean.getBoolean("contours");
    if (contours) ContourFilter.register(inst);
    if (RAY_CELLS) RayCells.register(inst, contours);
  }

  // JVM class loading may proceed after a transformation exception. Never accept such a run.
  static void check() {
    if (failure != null) throw new IllegalStateException("Headless adapter failed", failure);
    if (MOD_INDEX && !EnabledModIndex.installed) throw new IllegalStateException("Missing ModManager lookup hook");
    if (GRID && "after".equals(Counts.phase) && !GridSnapshot.installed)
      throw new IllegalStateException("Missing grid snapshot hook");
    if (RAY_CELLS && "after".equals(Counts.phase)) RayCells.report();
    if (IDENTITY_REMOVAL && "after".equals(Counts.phase) && !IdentityRemoval.installed)
      throw new IllegalStateException("Missing identity removal hook");
    if (RELATION_KEYS && "after".equals(Counts.phase) && !RelationKeys.installed)
      throw new IllegalStateException("Missing faction relation lookup hook");
    if (CODEX && "after".equals(Counts.phase) && !CodexLinks.installed)
      throw new IllegalStateException("Missing Codex links hook");
    if (DEMAND_SOURCES && "after".equals(Counts.phase)) DemandSources.report();
    if (FacingGuard.failure != null) throw FacingGuard.failure;
    if (!FacingGuard.installed && !"campaign".equals(System.getProperty("mode")))
      throw new IllegalStateException("No Ship.setFacing instrumentation");
    if (TickBoundary.failure != null) throw new IllegalStateException("Tick boundary failed", TickBoundary.failure);
    if (Boolean.getBoolean("cpuTextures")) {
      CpuTexture.requireInstalled();
      BootGraphics.requireInstalled();
    }
    if (Monitor.failure != null) throw new IllegalStateException("Render monitor failed", Monitor.failure);
    Spreadsheet.requireInstalled();
    TextScratch.report();
    if (Boolean.getBoolean("scopedLookup")) ScopedLookup.report();
    Solace.check();
    Higgs.check();
    if (!DirectImages.installed || !ResourceOrder.invoked) throw new IllegalStateException("Incomplete CPU loader");
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> cls, ProtectionDomain domain, byte[] input) {
    if (name == null) return null;
    try {
      if (COMBAT && OrderedMaps.MISSION.equals(name)) return OrderedMaps.fleets(input);
      if (COMBAT && OrderedMaps.CONTACTS.equals(name)) return OrderedMaps.contacts(input);
      if (COMBAT && OrderedLandings.BAY.equals(name)) return OrderedLandings.apply(input);
      if (COMBAT && OrderedThreats.EVALUATOR.equals(name)) return OrderedThreats.apply(input);
      if (COMBAT && OrderedThreats.SHIELD.equals(name) && Boolean.getBoolean("traceStreams"))
        return OrderedThreats.trace(input);
      if (MOD_INDEX && EnabledModIndex.TARGET.equals(name)) return EnabledModIndex.apply(input);
      if (GRID && GridSnapshot.TARGET.equals(name)) return GridSnapshot.apply(input);
      if (IDENTITY_REMOVAL && IdentityRemoval.REPO.equals(name)) return IdentityRemoval.apply(input);
      if (RELATION_KEYS && RelationKeys.TARGET.equals(name)) return RelationKeys.apply(input);
      if (CODEX && CodexLinks.TARGET.equals(name)) return CodexLinks.apply(input);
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
      if (DirectImages.TARGET.equals(name)) return DirectImages.apply(input);
      if (FacingGuard.SHIP.equals(name)) {
        var guarded = FacingGuard.apply(input);
        return FacingTrace.ENABLED ? FacingTrace.apply(guarded, false) : guarded;
      }
      if (FacingTrace.ENABLED && FacingTrace.BASE.equals(name)) return FacingTrace.apply(input, true);
      byte[] boundary = TickBoundary.apply(name, input);
      if (boundary != null) return boundary;
      byte[] compatibility = PackCompat.apply(name, input);
      if (compatibility != null) return compatibility;
      if ("org/boxutil/config/BoxConfigGUI".equals(name)) return NoGpuBoxUtil.apply(input);
      if ("cmu/shaders/BaseRenderPlugin".equals(name)) return NoGpuCmu.apply(input);
      byte[] stub = stubs.get(name);
      return stub == null ? null : StubSymbols.supplement(name, input, stub);
    } catch (RuntimeException | LinkageError problem) {
      failure = new IllegalStateException(name, problem);
      failure.printStackTrace();
      return null;
    }
  }
}
