import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import com.fs.state.AppState;
import com.starsector.prepatcher.headless.core.CampaignSession;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** A fresh RC10 campaign. Consume explicit decisions between ticks and keep saves private. */
final class CampaignSetup {
  private TitleScreenState title;

  // AppDriver.begin installs currState immediately before traverse. This worker runs no UI loop.
  static void activate(AppState state, GameState expected) throws ReflectiveOperationException {
    var driver = AppDriver.getInstance();
    var current = AppDriver.class.getDeclaredField("currState");
    current.setAccessible(true);
    current.set(driver, state);
    if (driver.getCurrentState() != state || Global.getCurrentState() != expected)
      throw new IllegalStateException("Could not activate " + expected);
  }

  static Path checkStage() throws Exception {
    Path root = Path.of("/lab/set");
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

  CampaignSession generate() throws Exception {
    checkStage();
    CampaignGenerators.require(CampaignGameManager.class);
    CampaignGuards.require(CampaignState.class);
    var driver = AppDriver.getInstance();
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    boolean efStation = Boolean.getBoolean("efStationKey");
    if (efStation) CampaignEuropa.require(plugins);
    var nex =
        plugins.stream().filter(p -> p.getClass().getName().equals("exerelin.plugins.ExerelinModPlugin")).findFirst();
    title = nex.isPresent() || CampaignGenerators.RELOAD ? new TitleScreenState() : null;
    if (nex.isPresent()) {
      // The desktop title screen initializes Codex categories and Nexerelin quest choices.
      System.out.println("[Campaign] initializing Codex and Nexerelin");
      title.init(driver.getSession());
      Class<?> q =
          Class.forName("exerelin.campaign.questskip.QuestChainSkipEntry", true, nex.get().getClass().getClassLoader());
      if (q.getMethod("getEntries").invoke(null) == null) q.getMethod("initEntries").invoke(null);
    }
    var state = new CampaignState();
    state.init(driver.getSession());
    @SuppressWarnings("unchecked") // RC10 declares a raw map even for the built-in string session keys.
    java.util.Map<Object, Object> session = driver.getSession();
    session.put("campaign state in session", state);
    var cc = new com.fs.starfarer.campaign.save.OOoO();
    cc.getPerson().getName().setFirst("Test");
    cc.setSectorSize(nex.isPresent() ? "normal" : "small");
    cc.setSectorAge(nex.isPresent() ? StarAge.OLD : StarAge.AVERAGE);
    var seed = new CampaignSeed(Long.getLong("seed", 123456L));
    seed.configure(cc);
    cc.setWithTimePass(false);
    cc.setCampaignHelpEnabled(false);
    cc.addStartingFleetMember("lasher_Standard", FleetMemberType.SHIP);
    cc.getStartingCargo().addCrew(100);
    cc.getStartingCargo().addFuel(100);
    cc.getStartingCargo().addSupplies(100);

    var save = CampaignGenerators.INITIAL_SAVE ? new CampaignSave() : null;
    var observer = new BaseModPlugin() {
      boolean loaded;
      @Override
      public void onNewGame() {
        seed.report("onNewGame", cc, CampaignEngine.getInstance(), StarSystemGenerator.random);
      }
      @Override
      public void onNewGameAfterProcGen() {
        seed.report("onNewGameAfterProcGen", cc, CampaignEngine.getInstance(), StarSystemGenerator.random);
      }
      @Override
      public void onGameLoad(boolean newGame) {
        if (!newGame || loaded || !com.fs.starfarer.api.Global.getSettings().isGeneratingNewGame())
          throw new AssertionError("Expected a single new campaign");
        seed.report("onGameLoad", cc, CampaignEngine.getInstance(), StarSystemGenerator.random);
        loaded = true;
        System.out.println("[Campaign] reached onGameLoad before initial save");
      }
      @Override
      public void beforeGameSave() {
        if (save == null || !loaded || !CampaignEngine.hasInstance())
          throw new AssertionError("Unexpected attempt to save");
        try {
          // RC10 creates the slot only after all beforeGameSave callbacks return.
          save.before(checkStage(), CampaignEngine.getInstance().getSaveDirName(),
              com.fs.starfarer.api.Global.getSettings().isGeneratingNewGame());
          CampaignReload.trace("beforeGameSave");
        } catch (Exception e) {
          throw new AssertionError("Invalid private campaign save directory", e);
        }
      }
      @Override
      public void afterGameSave() {
        if (save == null) throw new AssertionError("Unexpected afterGameSave");
        save.after(com.fs.starfarer.api.Global.getSettings().isGeneratingNewGame());
        CampaignReload.trace("afterGameSave");
      }
      @Override
      public void onGameSaveFailed() {
        if (save == null) throw new AssertionError("Unexpected onGameSaveFailed");
        save.failed();
      }
    };
    plugins.add(observer);
    try {
      if (!ModManager.getInstance().getEnabledModPlugins().contains(observer))
        throw new IllegalStateException("No generation observer");
      System.out.println("[Campaign] generating sector seed=" + seed.value());
      String error = CampaignGameManager.o00000(cc, state);
      if (error != null || !observer.loaded || com.fs.starfarer.api.Global.getSettings().isGeneratingNewGame())
        throw new IllegalStateException("Incomplete campaign creation, manager result=" + error);
      if (save != null) {
        if (!CampaignEngine.hasInstance()) throw new IllegalStateException("Campaign disappeared during save");
        save.verify(checkStage(), CampaignEngine.getInstance().getSaveDirName());
      }
      System.out.println("[Campaign] generation complete, isGeneratingNewGame=false");
    } finally {
      plugins.remove(observer);
    }
    if (efStation) CampaignEuropa.verify(com.fs.starfarer.api.Global.getSector(), "created");
    boolean initialLoad = CampaignGenerators.RELOAD && save != null;
    if (initialLoad) {
      CampaignReload.load(save, state, title);
      checkStage();
      if (efStation) CampaignEuropa.verify(com.fs.starfarer.api.Global.getSector(), "reloaded");
    }
    var engine = CampaignEngine.getInstance();
    if (!initialLoad) state.setEngine(engine);
    prepare(state, engine);
    System.out.printf("[Campaign] systems=%d markets=%d ships=%d%n", engine.getStarSystems().size(),
        engine.getEconomy().getMarketsCopy().size(), CampaignRoster.memberCount(engine.getPlayerFleet()));
    return new CampaignSession(state, engine);
  }

  CampaignState reload(CampaignCheckpoint checkpoint) throws Exception {
    if (title == null || !CampaignGenerators.RELOAD || CampaignGenerators.SAVE_AT <= 0)
      throw new IllegalStateException("Checkpoint reload not configured");
    var driver = AppDriver.getInstance();
    @SuppressWarnings("unchecked")
    java.util.Map<Object, Object> session = driver.getSession();
    var state = new CampaignState();
    state.init(session);
    if (session.put("campaign state in session", state) != driver.getCurrentState())
      throw new IllegalStateException("Unexpected campaign state before reload");
    CampaignReload.load(checkpoint.slot(), state, title);
    checkStage();
    if (Boolean.getBoolean("efStationKey")) CampaignEuropa.verify(Global.getSector(), "reloaded");
    prepare(state, CampaignEngine.getInstance());
    return state;
  }

  private static void prepare(CampaignState state, CampaignEngine engine) throws Exception {
    CampaignWorldIds.setup("prepare");
    CampaignChanges.watch(engine);
    activate(state, GameState.CAMPAIGN);
    var prepare = CampaignState.class.getDeclaredMethod("prepare");
    prepare.setAccessible(true);
    prepare.invoke(state);
    if (state.getScreenPanel() == null || state.getCore() == null
        || AppDriver.getInstance().getCurrentState() != state) {
      throw new IllegalStateException("Campaign state did not initialize");
    }
    CampaignGuards.require(state.getClass());
  }
}
