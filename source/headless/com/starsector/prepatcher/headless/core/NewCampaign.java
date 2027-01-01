package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.OOoO;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

/** Create one fresh sector after loading campaign resources in a private RC10 process. */
public class NewCampaign {
  private static boolean started;
  private Path root;
  protected TitleScreenState title;

  private static synchronized void claim() {
    if (started) throw new IllegalStateException("Campaign generation already started");
    started = true;
  }

  protected final Path checkStage() throws Exception {
    return checkStage(root);
  }

  static Path checkStage(Path root) throws Exception {
    Path saves = root.resolve("saves");
    Path actual = Path.of((String) StarfarerSettings.class.getMethod("oÓ0000").invoke(null)).toRealPath();
    if (!Files.isSameFile(Path.of(""), root.resolve("starsector-core")) || !actual.equals(saves)
        || !Files.isDirectory(saves, LinkOption.NOFOLLOW_LINKS)) {
      throw new IllegalStateException("Expected private save directory");
    }
    try (var all = Files.walk(saves)) {
      if (all.anyMatch(Files::isSymbolicLink)) throw new IllegalStateException("Link in private saves");
    }
    return saves;
  }

  /** RC10 skips Random.setSeed when CharacterCreationData.getSeed() is nonpositive. */
  public static class Seed {
    protected final long value;

    protected Seed(long value) {
      if (value <= 0) throw new IllegalArgumentException("Expected a positive campaign seed");
      this.value = value;
    }

    public final void configure(CharacterCreationData cc) {
      cc.setSeed(value);
      cc.setSeedString("MN-" + value);
      if (cc.getSeed() != value || !cc.getSeedString().equals("MN-" + value))
        throw new IllegalStateException("Campaign seed did not reach character creation");
    }
  }

  /** Apply character choices, then assign the authoritative seed before sector generation. */
  public final CampaignSession create(long seed, Consumer<CharacterCreationData> configure, Path privateRoot)
      throws Exception {
    return create(configured(seed, configure), privateRoot);
  }

  static Callable<CharacterCreationData> configured(long seed, Consumer<CharacterCreationData> configure) {
    Objects.requireNonNull(configure);
    var world = new Seed(seed);
    return () -> Rc10.character(world, configure);
  }

  final CampaignSession create(Callable<CharacterCreationData> character, Path privateRoot) throws Exception {
    var state = initializeState(privateRoot);
    var cc = character.call();
    generate(ModManager.getInstance().getEnabledModPlugins(), cc, state);
    attach(state);
    var engine = CampaignEngine.getInstance();
    prepare(state, engine);
    return new CampaignSession(state, engine);
  }

  final CampaignSession load(CampaignRandom.SavedStreams saved, Path privateRoot) throws Exception {
    CampaignRandom.enterReload();
    var state = initializeState(privateRoot);
    var driver = AppDriver.getInstance();
    GameResources.activate(title, GameState.TITLE);
    CampaignEngine.resetInstance();
    String error = CampaignGameManager.o00000(saved.slot().toString(), state, state);
    if (error != null && !Global.LOADING_SAVE && !CampaignEngine.hasInstance())
      throw new CampaignCheckpoint.LoadFailure(error, null);
    if (error != null || Global.LOADING_SAVE || !CampaignEngine.hasInstance()
        || driver.getCurrentState() != title || Global.getCurrentState() != GameState.TITLE)
      throw new IllegalStateException("Incomplete campaign load, manager result=" + error);
    var engine = CampaignEngine.getInstance();
    if (engine.getCampaignUI() != state || engine != Global.getSector() || engine != Global.getFactory())
      throw new IllegalStateException("Unexpected private sector");
    ((PlayerCampaign) state).restore(saved, engine);
    prepare(state, engine);
    return new CampaignSession(state, engine);
  }

  private CampaignState initializeState(Path privateRoot) throws Exception {
    Path stage = Objects.requireNonNull(privateRoot).toAbsolutePath().normalize();
    checkStage(stage);
    CampaignCreation.require(CampaignGameManager.class);
    requireDevice(CampaignState.class);
    claim();
    root = stage;
    var driver = AppDriver.getInstance();
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    initialize(plugins);
    if (CampaignCreation.checkpoints() && title == null) title = new TitleScreenState();
    CampaignState state = HeadlessAgent.hasPilotInput() ? new PlayerCampaign(stage.resolve("saves")) : new CampaignState();
    state.init(driver.getSession());
    if (state instanceof PlayerCampaign) driver.addState(state);
    @SuppressWarnings("unchecked") // RC10 declares a raw map even for the built-in string session keys.
    java.util.Map<Object, Object> session = driver.getSession();
    session.put("campaign state in session", state);
    return state;
  }

  /** The caller explicitly chooses whether and when to save, then whether to resume the slot. */
  public final CampaignCheckpoint checkpoint() {
    if (!CampaignCreation.checkpoints() || title == null)
      throw new IllegalStateException("Campaign checkpoints not enabled");
    return new CampaignCheckpoint(this, false, true, false);
  }

  protected void requireDevice(Class<?> state) {
    CampaignDevice.require(state);
  }

  protected void initialize(List<ModPlugin> plugins) throws Exception {}

  protected void generate(List<ModPlugin> plugins, CharacterCreationData cc, CampaignState state) throws Exception {
    String error = CampaignGameManager.o00000((OOoO) cc, state);
    if (error != null || Global.getSettings().isGeneratingNewGame() || !CampaignEngine.hasInstance())
      throw new IllegalStateException("Incomplete campaign creation, manager result=" + error);
  }

  protected void attach(CampaignState state) throws Exception {
    state.setEngine(CampaignEngine.getInstance());
  }

  protected void prepare(CampaignState state, CampaignEngine engine) throws Exception {
    Rc10.prepare(state);
    requireDevice(state instanceof PlayerCampaign ? CampaignState.class : state.getClass());
  }

  // Keep the verifier from resolving RC10 hierarchy edges while the agent is being installed.
  static final class Rc10 {
    static Runnable prepareMenu() throws ReflectiveOperationException {
      // CharacterStats.readResolve consults the title's listener manager. Set up the empty menu
      // before activating a world stream, just as RC10 does before choosing a sector seed.
      CampaignEngine.getInstance();
      // Completed missions advance RC10's salvage seed sequence. Replays enter the sector directly.
      var field = com.fs.starfarer.api.util.Misc.class.getDeclaredField("seedUniquifier");
      field.setAccessible(true);
      var sequence = (java.util.concurrent.atomic.AtomicLong) field.get(null);
      long initial = sequence.get();
      return () -> sequence.set(initial);
    }

    static CharacterCreationData read(long seed, byte[] character) throws ReflectiveOperationException {
      var cc = new OOoO();
      var serializer = CampaignGameManager.class.getMethod("new", String.class)
          .invoke(null, CampaignGameManager.õ00000);
      // Let the game resolve its own scripts and references, including the root captured by both callbacks.
      Object loaded = serializer.getClass().getMethod("fromXML", String.class, Object.class)
          .invoke(serializer, new String(character, StandardCharsets.UTF_8), cc);
      if (loaded != cc || cc.getSeed() != seed || cc.getSeedString() == null)
        throw new IllegalArgumentException("Invalid RC10 character or mismatched seed");
      CampaignEngine.resetInstance();
      return cc;
    }

    static CharacterCreationData character(Seed seed, Consumer<CharacterCreationData> configure) {
      var cc = new OOoO();
      configure.accept(cc);
      seed.configure(cc);
      return cc;
    }

    static void prepare(CampaignState state) throws Exception {
      GameResources.activate(state, GameState.CAMPAIGN);
      var prepare = CampaignState.class.getDeclaredMethod("prepare");
      prepare.setAccessible(true);
      prepare.invoke(state);
      if (state.getScreenPanel() == null || state.getCore() == null
          || AppDriver.getInstance().getCurrentState() != state) {
        throw new IllegalStateException("Campaign state did not initialize");
      }
    }
  }
}
