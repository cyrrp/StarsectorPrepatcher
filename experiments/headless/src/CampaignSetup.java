import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.procgen.StarAge;
import com.fs.starfarer.api.impl.campaign.procgen.StarSystemGenerator;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import com.starsector.prepatcher.headless.compat.NexCampaign;
import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.starsector.prepatcher.headless.core.CampaignSession;
import java.util.List;

/** A fresh RC10 campaign. Consume explicit decisions between ticks and keep saves private. */
final class CampaignSetup extends NexCampaign {
  private boolean efStation, nex;
  private CampaignSave save;

  CampaignSession generate() throws Exception {
    return create(Long.getLong("seed", 123456L), this::configure);
  }

  @Override
  protected void requireDevice(Class<?> state) {
    CampaignGuards.require(state);
  }

  @Override
  protected void initialize(List<ModPlugin> plugins) throws Exception {
    efStation = Boolean.getBoolean("efStationKey");
    if (efStation) CampaignEuropa.require(plugins);
    super.initialize(plugins);
    nex = title != null;
    if (!nex && CampaignGenerators.RELOAD) title = new TitleScreenState();
  }

  @Override
  protected void initializeTitle(ClassLoader loader) throws Exception {
    System.out.println("[Campaign] initializing Codex and Nexerelin");
    super.initializeTitle(loader);
  }

  private void configure(CharacterCreationData cc) {
    cc.getPerson().getName().setFirst("Test");
    cc.setSectorSize(nex ? "normal" : "small");
    cc.setSectorAge(nex ? StarAge.OLD : StarAge.AVERAGE);
    cc.setWithTimePass(false);
    cc.setCampaignHelpEnabled(false);
    cc.addStartingFleetMember("lasher_Standard", FleetMemberType.SHIP);
    cc.getStartingCargo().addCrew(100);
    cc.getStartingCargo().addFuel(100);
    cc.getStartingCargo().addSupplies(100);
  }

  @Override
  protected void generate(List<ModPlugin> plugins, CharacterCreationData cc, CampaignState state) throws Exception {
    var seed = new CampaignSeed(cc.getSeed());
    save = CampaignGenerators.INITIAL_SAVE ? new CampaignSave() : null;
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
        if (!newGame || loaded || !Global.getSettings().isGeneratingNewGame())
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
              Global.getSettings().isGeneratingNewGame());
          CampaignReload.trace("beforeGameSave");
        } catch (Exception e) {
          throw new AssertionError("Invalid private campaign save directory", e);
        }
      }
      @Override
      public void afterGameSave() {
        if (save == null) throw new AssertionError("Unexpected afterGameSave");
        save.after(Global.getSettings().isGeneratingNewGame());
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
      System.out.println("[Campaign] generating sector seed=" + cc.getSeed());
      super.generate(plugins, cc, state);
      if (!observer.loaded) throw new IllegalStateException("Missing campaign load callback");
      if (save != null) {
        if (!CampaignEngine.hasInstance()) throw new IllegalStateException("Campaign disappeared during save");
        save.verify(checkStage(), CampaignEngine.getInstance().getSaveDirName());
      }
      System.out.println("[Campaign] generation complete, isGeneratingNewGame=false");
    } finally {
      plugins.remove(observer);
    }
  }

  @Override
  protected void attach(CampaignState state) throws Exception {
    if (efStation) CampaignEuropa.verify(Global.getSector(), "created");
    if (CampaignGenerators.RELOAD && save != null) {
      CampaignReload.load(save, state, title);
      checkStage();
      if (efStation) CampaignEuropa.verify(Global.getSector(), "reloaded");
    } else super.attach(state);
  }

  @Override
  protected void prepare(CampaignState state, CampaignEngine engine) throws Exception {
    prepareObserved(state, engine);
    Audit.report(engine);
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
    prepareObserved(state, CampaignEngine.getInstance());
    return state;
  }

  private void prepareObserved(CampaignState state, CampaignEngine engine) throws Exception {
    Audit.begin(engine);
    super.prepare(state, engine);
  }

  private static final class Audit {
    static void begin(CampaignEngine engine) {
      CampaignWorldIds.setup("prepare");
      CampaignChanges.watch(engine);
    }

    static void report(CampaignEngine engine) {
      System.out.printf("[Campaign] systems=%d markets=%d ships=%d%n", engine.getStarSystems().size(),
          engine.getEconomy().getMarketsCopy().size(), CampaignRoster.memberCount(engine.getPlayerFleet()));
    }
  }
}
