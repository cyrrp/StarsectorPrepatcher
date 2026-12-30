package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Entry point for an isolated combat or campaign host. Install before Prepatcher in a fresh RC10 process. */
public final class HeadlessAgent implements ClassFileTransformer {
  private static Instrumentation instrumentation;
  private static Rc10RandomCalls calls;
  private static CampaignRandomCalls worldCalls;
  private static boolean campaignMode, encounters;
  private static boolean codexLinks, relationKeys, hostility, checkpoints;
  private static NewCampaign campaign;
  private static int imageWorkers;
  private static Path catalogInput, catalogOutput;
  private static boolean frPluginOrder;
  private static boolean queries;
  private static boolean indexedAssets;
  private static boolean deferTrails, deferArcs, events;
  private static Profile profile = new Profile();
  private static volatile IllegalStateException failure;
  private final Transform transform;

  /** Receives the current class in the agent chain. Return null to leave it untouched. */
  @FunctionalInterface
  private interface Transform {
    byte[] apply(ClassLoader loader, String name, byte[] input);
  }

  /** One set of bindings for startup, class definition and simulation scopes. */
  public static class Profile {
    protected boolean option(String value) {
      return false;
    }
    protected ClassDesc lookupOwner() {
      return null;
    }
    protected void installLookup(Instrumentation inst) {}
    protected void finishLoading() {}
    protected void check(boolean indexedAssets) {}
    protected void install(Instrumentation inst) {}
    protected void beforeInit(CombatEngineAPI engine) {}
    protected void beforeDestroy() {}
    protected byte[] adapt(ClassLoader loader, String name, byte[] input) {
      return null;
    }
    protected final boolean campaign() {
      return campaignMode;
    }
    protected CampaignRandom worldRandom(long seed) {
      return new CampaignRandom(seed);
    }
    protected CampaignRandomCalls worldCalls(ClassDesc runtime) {
      return new CampaignRandomCalls(runtime);
    }
    protected NewCampaign newCampaign() {
      return new NewCampaign();
    }
    protected Rc10RandomCalls calls() {
      return new Rc10RandomCalls();
    }
    protected void startRandom(long seed) {
      CombatRandom.start(seed);
    }
    protected CombatRegistry openRegistry(long seed) {
      return CombatRegistry.open();
    }
    protected void finishBattle() throws ReflectiveOperationException {}
  }

  static Profile profile() {
    return profile;
  }

  private HeadlessAgent(Transform transform) {
    this.transform = transform;
  }

  public static void premain(String arguments, Instrumentation inst) {
    install(arguments, inst, null);
  }

  /** The full agent can install compatibility rules after the core and before Prepatcher. */
  public static synchronized void install(String arguments, Instrumentation inst, Profile compatibility) {
    if (instrumentation != null) throw new IllegalStateException("Expected one headless agent");
    if (compatibility != null) profile = compatibility;
    if (arguments != null) {
      for (String option : arguments.split(",", -1)) switch (option) {
        case "workers=1", "workers=2", "workers=3" -> {
          if (imageWorkers != 0) throw new IllegalArgumentException("Repeated image worker count");
          imageWorkers = Integer.parseInt(option.substring("workers=".length()));
        }
        case "fr-plugin-order" -> frPluginOrder = true;
        case "campaign" -> campaignMode = true;
        case "checkpoints" -> checkpoints = true;
        case "encounters" -> encounters = true;
        case "codex-links" -> codexLinks = true;
        case "relation-keys" -> relationKeys = true;
        case "hostility" -> hostility = true;
        case "queries" -> queries = true;
        case "indexed-assets" -> indexedAssets = true;
        case "defer-trails" -> deferTrails = true;
        case "defer-arcs" -> deferArcs = true;
        case "events" -> events = true;
        default -> {
          if (option.startsWith("read-catalog=") || option.startsWith("write-catalog=")) {
            var path = option.substring(option.indexOf('=') + 1);
            if (path.isEmpty() || catalogInput != null || catalogOutput != null)
              throw new IllegalArgumentException("Expected one texture catalog path");
            if (option.startsWith("read-")) catalogInput = Path.of(path);
            else catalogOutput = Path.of(path);
          } else if (!profile.option(option)) throw new IllegalArgumentException("Unknown headless option: " + option);
        }
      }
    }
    if (!campaignMode && (encounters || codexLinks || relationKeys || hostility || checkpoints))
      throw new IllegalArgumentException("Campaign options require campaign");
    instrumentation = inst;
    if (campaignMode) inst.addTransformer(new CampaignCreation(checkpoints));
    inst.addTransformer(new HeadlessAgent(HeadlessAgent::core));
    if (indexedAssets) {
      InitPaths.register(inst, profile.lookupOwner(), false, true, false);
      profile.installLookup(inst);
      Spreadsheet.register(inst, false, true, false);
    }
    if (deferTrails || events) ContrailEvents.register(inst);
    if (compatibility != null) {
      profile.install(inst);
      inst.addTransformer(new HeadlessAgent(profile::adapt));
    }
    if (queries) CollisionQueries.install(inst, true, true, true);
  }

  private static synchronized void start(CampaignRandom world) {
    if (instrumentation == null) throw new IllegalStateException("Missing headless -javaagent");
    if (calls != null || worldCalls != null) throw new IllegalStateException("Headless resources already started");
    if (campaignMode != (world != null)) throw new IllegalStateException("Wrong headless campaign option");
    if (!campaignMode || encounters) DebrisEvents.register(instrumentation, events);
    ClassDesc owner = null;
    if (campaignMode) {
      worldCalls = profile.worldCalls(world.getClass().describeConstable().orElseThrow());
      owner = worldCalls.register(instrumentation);
    }
    if (!campaignMode || encounters) {
      calls = profile.calls();
      calls.register(instrumentation, owner);
    }
    InputQueries.register(instrumentation, null);
  }

  /** Called by the host after both agents' premain methods. Reuse resources across missions. */
  public static void loadCombat(List<String> expectedOrder) throws Exception {
    load(expectedOrder, null);
  }

  /** One fresh sector per private process. The host owns the campaign streams until process exit. */
  public static CampaignSession loadCampaign(List<String> expectedOrder, long seed,
      Consumer<CharacterCreationData> configure, Path privateRoot) throws Exception {
    Objects.requireNonNull(configure);
    Objects.requireNonNull(privateRoot);
    var world = profile.worldRandom(seed);
    load(expectedOrder, world);
    CampaignRandom.activate(world);
    try {
      if (hostility) HostilitySums.start();
      var factory = profile.newCampaign();
      var session = factory.create(seed, configure, privateRoot);
      CampaignRandom.enterSimulation();
      check();
      if (codexLinks && !CodexLinks.installed()) throw new IllegalStateException("Missing Codex links hook");
      if (relationKeys && !RelationKeys.installed()) throw new IllegalStateException("Missing faction lookup hook");
      if (checkpoints) campaign = factory;
      return session;
    } catch (Exception | Error failure) {
      if (hostility) HostilitySums.release();
      CampaignRandom.finish();
      throw failure;
    }
  }

  public static CampaignCheckpoint checkpoint() {
    if (campaign == null) throw new IllegalStateException("Campaign checkpoints not enabled");
    return campaign.checkpoint();
  }

  /** End the sector owner's streams and release any retained economy snapshot. */
  public static void finishCampaign() {
    CampaignRandom.finish();
    campaign = null;
    if (hostility) HostilitySums.finish();
  }

  static void requireEncounters() {
    if (!encounters || calls == null || worldCalls == null)
      throw new IllegalStateException("Load a campaign with the encounters option first");
  }

  private static boolean directImages() {
    return imageWorkers != 0 || catalogInput != null || catalogOutput != null || TextureCatalog.selected();
  }

  private static void load(List<String> expectedOrder, CampaignRandom world) throws Exception {
    try (var catalog = catalogInput != null ? TextureCatalog.reuse(catalogInput)
        : catalogOutput != null ? TextureCatalog.record() : null) {
      loadResources(expectedOrder, world);
      if (catalogOutput != null) catalog.save(catalogOutput);
    }
  }

  private static void loadResources(List<String> expectedOrder, CampaignRandom world) throws Exception {
    start(world);
    try {
      if (campaignMode) CampaignMarkets.requireHooks();
      var resources = GameResources.configure(expectedOrder, (mods, jars) -> {
        if (calls == null) ScriptHierarchy.resources(jars);
        else calls.resources(jars);
      });
      check();
      if (indexedAssets) InitPaths.requireInstalled();
      if (queries && !EnabledModIndex.installed()) throw new IllegalStateException("Missing ModManager lookup hook");
      resources.load(campaignMode);
      if (indexedAssets) Spreadsheet.requireInstalled();
      if (indexedAssets && !SpecSource.installed()) throw new IllegalStateException("Missing SpecStore lookup hook");
      PluginOrder.check(frPluginOrder);
    } finally {
      if (indexedAssets) profile.finishLoading();
      if (directImages()) DirectImages.stop();
    }
    check();
  }

  /** ClassFileTransformer exceptions are ignored by the VM. Check again after lazy game code ran. */
  public static void check() {
    var problem = failure;
    if (problem != null) throw problem;
    InputQueries.check();
    FacingGuard.check(false);
    profile.check(indexedAssets);
    if (queries) CollisionQueries.check();
    if (calls != null) calls.check();
    if (worldCalls != null) worldCalls.check();
  }

  static void checkDeployment() {
    check();
    FacingGuard.check(true);
    DebrisEvents.requireInstalled();
    if (queries && !IdentityRemoval.installed()) throw new IllegalStateException("Missing ObjectRepository hook");
    if (queries && !WeaponListeners.installed()) throw new IllegalStateException("Missing weapon range queries");
  }

  static boolean recording() {
    return events;
  }

  static boolean beginGeometry() {
    if (deferArcs) CombatRandom.deferArcs();
    if (deferTrails || events) ContrailEvents.begin(deferTrails, events);
    return deferTrails || events;
  }

  private static byte[] core(ClassLoader loader, String name, byte[] input) {
    if (name == null) return null;
    if (campaignMode) {
      var guarded = CampaignDevice.apply(loader, name, input);
      if (guarded != null) return guarded;
    }
    return switch (name) {
      case DirectImages.TARGET -> {
        if (directImages()) yield DirectImages.apply(input, imageWorkers);
        var files = CpuTextureLoader.files();
        yield files == null ? null : DirectImages.observe(input, files);
      }
      case SpecSource.TARGET -> indexedAssets ? SpecSource.apply(input) : null;
      case CodexLinks.TARGET -> codexLinks ? CodexLinks.apply(input) : null;
      case RelationKeys.TARGET -> relationKeys ? RelationKeys.apply(input) : null;
      case HostilitySums.AGGREGATE -> hostility ? HostilitySums.aggregate(input) : null;
      case HostilitySums.RELATION -> hostility ? HostilitySums.relations(input) : null;
      case CpuTextureLoader.TARGET -> CpuTextureLoader.apply(input, imageWorkers != 0);
      case FacingGuard.SHIP -> FacingGuard.apply(input);
      case LazyRay.TARGET -> LazyRay.apply(name, input);
      case ShipRegistration.TARGET -> ShipRegistration.apply(input);
      case EnabledModIndex.TARGET -> queries ? EnabledModIndex.apply(input) : null;
      case IdentityRemoval.REPO -> queries ? IdentityRemoval.apply(input) : null;
      case WeaponListeners.UTIL -> queries ? WeaponListeners.utility(input) : null;
      case StartupDevice.RESOURCES -> {
        var out = StartupDevice.apply(name, input);
        yield frPluginOrder ? PluginOrder.apply(out) : out;
      }
      default -> {
        byte[] ordered = CombatOrder.apply(name, input);
        yield ordered != null ? ordered : StartupDevice.apply(name, input);
      }
    };
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (loader == null) return null;
    try {
      return transform.apply(loader, name, input);
    } catch (RuntimeException | LinkageError error) {
      if (failure == null) failure = new IllegalStateException("Headless transformation failed for " + name, error);
      return null;
    }
  }
}
