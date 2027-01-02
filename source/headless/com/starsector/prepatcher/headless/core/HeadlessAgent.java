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
  private static SimulationHooks runtime;
  private static boolean campaignMode, encounters;
  private static boolean pilotInput;
  private static Runnable restoreCampaignSeed;
  private static boolean checkpoints;
  private static NewCampaign campaign;
  private static int imageWorkers;
  private static Path catalogInput, catalogOutput;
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
    protected boolean originalDevice = true, cpuTextures = true;
    protected boolean specSource, modIndex, identityRemoval, rangeSnapshots;
    protected boolean codexLinks, relationKeys, hostility;
    protected ClassDesc codexProbe, priorityOwner;
    protected boolean frPluginOrder;

    protected void prepare(Instrumentation inst) {
      if (campaignMode) inst.addTransformer(new CampaignCreation(checkpoints));
    }

    protected void installAssets(Instrumentation inst) {
      if (!indexedAssets) return;
      InitPaths.register(inst, lookupOwner(), false, true, false);
      installLookup(inst);
      Spreadsheet.register(inst, false, true, false);
    }

    protected void installQueries(Instrumentation inst) {
      if (queries) CollisionQueries.install(inst, true, true, true);
    }

    protected byte[] order(String name, byte[] input) {
      return CombatOrder.apply(name, input);
    }

    protected byte[] images(byte[] input) {
      if (directImages()) return DirectImages.apply(input, imageWorkers);
      var files = CpuTextureLoader.files();
      return files == null ? null : DirectImages.observe(input, files);
    }

    protected byte[] textures(byte[] input) {
      return CpuTextureLoader.apply(input, imageWorkers != 0);
    }

    protected byte[] core(ClassLoader loader, String name, byte[] input) {
      if (campaignMode) {
        var guarded = CampaignDevice.apply(loader, name, input, originalDevice, originalDevice || encounters);
        if (pilotInput && checkpoints && CampaignDevice.STATE.equals(name))
          return CampaignDevice.interactiveSaves(loader, guarded);
        if (guarded != null) return guarded;
      }
      return switch (name) {
        case DirectImages.TARGET -> images(input);
        case SpecSource.TARGET -> specSource ? SpecSource.apply(input) : null;
        case CodexLinks.TARGET -> codexLinks ? CodexLinks.apply(input, codexProbe) : null;
        case RelationKeys.TARGET -> relationKeys ? RelationKeys.apply(input) : null;
        case HostilitySums.AGGREGATE -> hostility ? HostilitySums.aggregate(input) : null;
        case HostilitySums.RELATION -> hostility ? HostilitySums.relations(input) : null;
        case CpuTextureLoader.TARGET -> cpuTextures ? textures(input) : null;
        case FacingGuard.SHIP -> FacingGuard.apply(input);
        case LazyRay.TARGET -> LazyRay.apply(name, input);
        case ShipRegistration.TARGET -> ShipRegistration.apply(input);
        case EnabledModIndex.TARGET -> modIndex ? EnabledModIndex.apply(input) : null;
        case IdentityRemoval.REPO -> identityRemoval ? IdentityRemoval.apply(input) : null;
        case WeaponListeners.UTIL -> rangeSnapshots ? WeaponListeners.utility(input) : null;
        case StartupDevice.RESOURCES ->
          PluginOrder.apply(cpuTextures ? StartupDevice.apply(name, input) : StartupDevice.omitLoadingScreen(input),
              priorityOwner, frPluginOrder);
        case StartupDevice.BATCH -> cpuTextures ? StartupDevice.apply(name, input) : null;
        default -> {
          byte[] ordered = order(name, input);
          yield ordered != null || !originalDevice ? ordered : StartupDevice.apply(name, input);
        }
      };
    }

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
    protected final boolean recordsPanels() {
      return campaignMode && pilotInput;
    }
    protected Class<? extends CampaignRandom> menuWorldType() {
      return CampaignRandom.class;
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
        case "fr-plugin-order" -> profile.frPluginOrder = true;
        case "campaign" -> campaignMode = true;
        case "checkpoints" -> checkpoints = true;
        case "encounters" -> encounters = true;
        case "codex-links" -> profile.codexLinks = true;
        case "relation-keys" -> profile.relationKeys = true;
        case "hostility" -> profile.hostility = true;
        case "queries" -> {
          queries = true;
          profile.modIndex = profile.identityRemoval = profile.rangeSnapshots = true;
        }
        case "indexed-assets" -> {
          indexedAssets = profile.specSource = true;
          profile.priorityOwner = PluginOrder.class.describeConstable().orElseThrow();
        }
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
    if (!campaignMode && (encounters || profile.codexLinks || profile.relationKeys || profile.hostility || checkpoints))
      throw new IllegalArgumentException("Campaign options require campaign");
    instrumentation = inst;
    profile.prepare(inst);
    inst.addTransformer(new HeadlessAgent(profile::core));
    profile.installAssets(inst);
    if (deferTrails || events) ContrailEvents.register(inst);
    if (compatibility != null) {
      profile.install(inst);
      inst.addTransformer(new HeadlessAgent(profile::adapt));
    }
    profile.installQueries(inst);
  }

  private static synchronized void start(Class<? extends CampaignRandom> world, boolean pilot) {
    if (instrumentation == null) throw new IllegalStateException("Missing headless -javaagent");
    if (runtime != null) throw new IllegalStateException("Headless resources already started");
    if (campaignMode != (world != null)) throw new IllegalStateException("Wrong headless campaign option");
    pilotInput = pilot;
    runtime = new SimulationHooks(
        campaignMode ? profile.worldCalls(world.describeConstable().orElseThrow()) : null,
        !campaignMode || encounters ? profile.calls() : null);
    runtime.register(instrumentation, runtime.battle() != null && events,
        new InputQueries(pilot ? PilotControls.class.describeConstable().orElseThrow() : null, pilot && campaignMode));
    if (pilot) {
      if (campaignMode) {
        instrumentation.addTransformer(new HeadlessAgent(PanelCalls::apply), true);
        instrumentation.addTransformer(new HeadlessAgent(TitleClipboard::apply), true);
        instrumentation.addTransformer(new HeadlessAgent(ScreenActions::apply), true);
      }
      if (!campaignMode) instrumentation.addTransformer(new HeadlessAgent(PilotMessages::apply), true);
    }
  }

  /** Called by the host after both agents' premain methods. Reuse resources across missions. */
  public static void loadCombat(List<String> expectedOrder) throws Exception {
    load(expectedOrder, null, false, null);
  }

  /** Enable RC10 polling for interactive flight and deterministic input replay. */
  public static void loadPilot(List<String> expectedOrder) throws Exception {
    load(expectedOrder, null, true, null);
  }

  /** Bind the private title session once. Standalone missions precede the optional sector. */
  public static void loadMenu(List<String> expectedOrder) throws Exception {
    loadMenu(expectedOrder, null);
  }

  public static void loadMenu(List<String> expectedOrder, java.nio.channels.SocketChannel stereo) throws Exception {
    if (!encounters) throw new IllegalStateException("The menu requires campaign,encounters");
    if (stereo != null) instrumentation.addTransformer(new HeadlessAgent(GameAudio::apply), true);
    load(expectedOrder, profile.menuWorldType(), true, stereo);
    restoreCampaignSeed = NewCampaign.Rc10.prepareMenu();
  }

  /** Keep the original creation scripts, their captured references and the accepted root together. */
  public static CampaignSession startPlayerCampaign(TitleOwner.NewGame game, Path privateRoot) throws Exception {
    Objects.requireNonNull(privateRoot);
    beginPlayerCampaign();
    return startCampaign(profile.worldRandom(game.character().getSeed()),
        factory -> factory.create(game, privateRoot));
  }

  /** Open an existing slot without creating a character or generating another sector. */
  public static CampaignSession loadPlayerCampaign(Path slot, Path privateRoot) throws Exception {
    if (!checkpoints) throw new IllegalStateException("Campaign checkpoints not enabled");
    var saves = NewCampaign.checkStage(privateRoot.toAbsolutePath().normalize());
    var saved = CampaignRandom.SavedStreams.read(saves, slot);
    beginPlayerCampaign();
    return startCampaign(profile.worldRandom(saved.seed()), factory -> factory.load(saved, privateRoot));
  }

  private static void beginPlayerCampaign() throws Exception {
    if (restoreCampaignSeed == null || CombatRandom.local() != null)
      throw new IllegalStateException("Expected an idle title session");
    restoreCampaignSeed.run();
    restoreCampaignSeed = null;
    GameResources.registerShuttle();
  }

  static boolean hasPilotInput() {
    return pilotInput;
  }

  /** One fresh sector per private process. The host owns the campaign streams until process exit. */
  public static CampaignSession loadCampaign(List<String> expectedOrder, long seed,
      Consumer<CharacterCreationData> configure, Path privateRoot) throws Exception {
    Objects.requireNonNull(configure);
    Objects.requireNonNull(privateRoot);
    var world = profile.worldRandom(seed);
    load(expectedOrder, world.getClass(), false, null);
    var character = NewCampaign.configured(seed, configure);
    return startCampaign(world, factory -> factory.create(character, privateRoot));
  }

  @FunctionalInterface
  private interface Sector {
    CampaignSession open(NewCampaign factory) throws Exception;
  }

  private static CampaignSession startCampaign(CampaignRandom world, Sector sector) throws Exception {
    CampaignRandom.activate(world);
    try {
      if (profile.hostility) HostilitySums.start();
      var factory = profile.newCampaign();
      var session = sector.open(factory);
      if (pilotInput) session.interactive();
      CampaignRandom.enterSimulation();
      check();
      if (profile.codexLinks && !CodexLinks.installed()) throw new IllegalStateException("Missing Codex links hook");
      if (profile.relationKeys && !RelationKeys.installed())
        throw new IllegalStateException("Missing faction lookup hook");
      if (checkpoints) campaign = factory;
      return session;
    } catch (Exception | Error failure) {
      if (profile.hostility) HostilitySums.release();
      CampaignRandom.finish();
      if (pilotInput) PlayerCampaign.release();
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
    if (pilotInput) PlayerCampaign.release();
    campaign = null;
    if (profile.hostility) HostilitySums.finish();
  }

  static void requireEncounters() {
    if (!encounters || runtime == null || runtime.battle() == null || runtime.sector() == null)
      throw new IllegalStateException("Load a campaign with the encounters option first");
  }

  private static boolean directImages() {
    return imageWorkers != 0 || catalogInput != null || catalogOutput != null || TextureCatalog.selected();
  }

  private static void load(List<String> expectedOrder, Class<? extends CampaignRandom> world, boolean pilot,
      java.nio.channels.SocketChannel stereo) throws Exception {
    try (var catalog = catalogInput != null ? TextureCatalog.reuse(catalogInput)
        : catalogOutput != null ? TextureCatalog.record() : null) {
      start(world, pilot);
      loadResources(expectedOrder, stereo);
      if (catalogOutput != null) catalog.save(catalogOutput);
    }
  }

  private static void loadResources(List<String> expectedOrder, java.nio.channels.SocketChannel stereo) throws Exception {
    try {
      if (campaignMode) CampaignMarkets.requireHooks(instrumentation);
      var resources = GameResources.configure(expectedOrder, (mods, jars) -> runtime.resources(jars));
      check();
      if (indexedAssets) InitPaths.requireInstalled();
      if (queries && !EnabledModIndex.installed()) throw new IllegalStateException("Missing ModManager lookup hook");
      if (stereo != null) GameAudio.start(stereo);
      resources.load(campaignMode);
      if (indexedAssets) Spreadsheet.requireInstalled();
      if (indexedAssets && !SpecSource.installed()) throw new IllegalStateException("Missing SpecStore lookup hook");
      PluginOrder.check(indexedAssets, profile.frPluginOrder);
    } finally {
      if (indexedAssets) profile.finishLoading();
      if (directImages()) DirectImages.stop();
    }
    check();
  }

  /** ClassFileTransformer exceptions are ignored by the VM. Check again after lazy game code ran. */
  public static void checkTransformations() {
    var problem = failure;
    if (problem != null) throw problem;
  }

  public static void check() {
    checkTransformations();
    InputQueries.check();
    FacingGuard.check(false);
    profile.check(indexedAssets);
    if (queries) CollisionQueries.check();
    if (runtime != null) runtime.check();
  }

  static void checkDeployment() throws ClassNotFoundException {
    // Both fleets can still be in reserve. Verify the same hook without
    // requiring an armed ship to have queried its range on the first frame.
    if (queries && !WeaponListeners.installed())
      Class.forName(WeaponListeners.UTIL.replace('/', '.'), false, HeadlessAgent.class.getClassLoader());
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

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (loader == null || name == null) return null;
    try {
      return transform.apply(loader, name, input);
    } catch (RuntimeException | LinkageError error) {
      if (failure == null) failure = new IllegalStateException("Headless transformation failed for " + name, error);
      return null;
    }
  }
}
