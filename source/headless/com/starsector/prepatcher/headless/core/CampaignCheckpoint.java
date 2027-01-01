package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModPlugin;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.SaveGameData;
import com.fs.starfarer.launcher.ModManager;
import com.fs.state.AppDriver;
import java.nio.file.Files;
import java.util.List;

/** The standalone checkpoint and RC10's private player save/load callbacks. */
public class CampaignCheckpoint extends BaseModPlugin {
  /** A rejected selection before the manager installed a replacement sector. */
  public static final class LoadFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    LoadFailure(String message, Throwable cause) { super(message, cause); }
  }

  private static CampaignCheckpoint loading;
  private final NewCampaign campaign;
  private final CampaignSave save;
  private final boolean reload, observe;
  protected final boolean initial;

  protected CampaignCheckpoint(NewCampaign campaign, boolean initial, boolean reload, boolean observe) {
    this.campaign = campaign;
    this.initial = initial;
    this.reload = reload;
    this.observe = observe;
    save = new CampaignSave(initial);
  }

  record Member(String id, String spec, String variant) {
  }

  // At the end of a normal RC10 location step the public copy has advanced
  // once more than SmoothMovementModule. The loader's advance(0) republishes
  // the module position. Check both snapshots without moving the fleet.
  record Motion(float x, float y, float vx, float vy) {
    Start afterZero(Start before) {
      if (Float.compare(x + vx * (1f / 60), before.x) != 0 || Float.compare(y + vy * (1f / 60), before.y) != 0)
        throw new IllegalStateException("Public position does not match the final location step");
      return new Start(before.ships, before.location, x, y, before.timestamp, before.credits, before.systems,
          before.markets);
    }
  }

  record Active(Motion movement, float vx, float vy, Integer crew, List<CampaignView.Member> roster) {
    static CampaignView.Member restoredStatus(CampaignView.Member member) {
      // FleetMember.writeReplace() drops a status when !needsRepairs().
      // getStatus() then builds a fresh ShipStatus at 1f. Compare this value
      // without materializing it or changing the raw strategic snapshot.
      if (member.firstHullFraction() != null) return member;
      return new CampaignView.Member(member.id(), member.spec(), member.variant(), member.baseCR(), 1f, member.hull(),
          member.permanentMods());
    }

    static Active read(SectorAPI sector) {
      var fleet = (CampaignFleet) sector.getPlayerFleet();
      var movement = fleet.getMovementModule();
      var p = movement.getLocation();
      var v = movement.getVelocity();
      var external = fleet.getVelocity();
      var data = fleet.getFleetData();
      return new Active(new Motion(p.x, p.y, v.x, v.y), external.x, external.y, CampaignRoster.crew(data),
          CampaignRoster.members(data)
              .map(m -> m.isFighterWing() ? CampaignRoster.read(m) : restoredStatus(CampaignRoster.read(m))).toList());
    }

    void check(SectorAPI sector) {
      var loaded = read(sector);
      if (!equals(loaded)) throw new IllegalStateException("Fleet changed: " + this + " to " + loaded);
    }

    Start expected(Start before) {
      if (Float.compare(vx, movement.vx) != 0 || Float.compare(vy, movement.vy) != 0)
        throw new IllegalStateException("External movement after fleet.advance");
      return movement.afterZero(before);
    }
  }

  protected record Start(List<Member> ships, String location, float x, float y, long timestamp, float credits,
      int systems, int markets) {
    static Start read(SectorAPI sector) {
      var data = (FleetData) sector.getPlayerFleet().getFleetData();
      return read(sector, CampaignRoster.members(data), CampaignRoster.credits(data).get());
    }

    static Start read(SectorAPI sector, java.util.stream.Stream<? extends FleetMemberAPI> members, float credits) {
      var fleet = sector.getPlayerFleet();
      var ships = members.map(m -> new Member(m.getId(), m.getSpecId(), m.getVariant().getHullVariantId())).toList();
      var p = fleet.getLocation();
      if (!Float.isFinite(p.x) || !Float.isFinite(p.y) || !Float.isFinite(credits))
        throw new IllegalStateException("Non-finite campaign start");
      return new Start(ships, fleet.getContainingLocation().getId(), p.x, p.y, sector.getClock().getTimestamp(),
          credits, sector.getStarSystems().size(), sector.getEconomy().getMarketsCopy().size());
    }

    void check(Start loaded) {
      if (!equals(loaded)) throw new IllegalStateException("Campaign start changed on load: " + this + " -> " + loaded);
    }

    void checkPlayer(Start loaded) {
      if (!ships.equals(loaded.ships) || !java.util.Objects.equals(location, loaded.location)
          || Float.compare(x, loaded.x) != 0 || Float.compare(y, loaded.y) != 0 || timestamp != loaded.timestamp)
        throw new IllegalStateException("Player or clock changed during reload: " + this + " -> " + loaded);
    }
  }

  private Start saved;
  private Active active;
  private int callbacks;
  private CampaignEngine loaded, verified;

  protected void saving(boolean generating) {}
  protected void written(boolean generating) {}
  protected void failed() {}
  protected void verified(String format, long bytes, long descriptor) {}
  protected void entries(List<String> names) {}
  protected void beforeReset() {}
  protected void afterReset() {}
  protected void afterLoad() {}
  protected void watch(CampaignEngine engine) {}
  protected void report(String stage, Start start) {}
  protected void motion(Start before, Start expected, float vx, float vy) {}
  protected boolean detail() {
    return false;
  }
  protected void trace(String stage, Start value) {}

  private void trace(String stage) {
    if (!reload) return;
    boolean capture = (observe || !initial) && stage.equals("beforeGameSave");
    if (!capture && !detail()) return;
    var next = Start.read(Global.getSector());
    if (capture) {
      saved = next;
      if (!initial) active = Active.read(Global.getSector());
    }
    if (detail()) trace(stage, next);
  }

  @Override
  public final void beforeGameSave() {
    if (loading != null) throw new AssertionError("Unexpected save during reload");
    boolean generating = Global.getSettings().isGeneratingNewGame();
    try {
      save.before(campaign.checkStage(), CampaignEngine.getInstance().getSaveDirName(), generating);
    } catch (Exception e) {
      throw new AssertionError("Invalid private campaign save directory", e);
    }
    saving(generating);
    trace("beforeGameSave");
  }

  @Override
  public final void afterGameSave() {
    boolean generating = Global.getSettings().isGeneratingNewGame();
    save.after(generating);
    written(generating);
    trace("afterGameSave");
  }

  @Override
  public final void onGameSaveFailed() {
    save.failed();
    failed();
  }

  protected final void verify() throws Exception {
    var contents = save.verify(campaign.checkStage(), CampaignEngine.getInstance().getSaveDirName());
    verified(contents.format(), contents.bytes(), contents.descriptor());
  }

  /** Only the owning session can open and verify the market save barrier. */
  public final CampaignSession.Snapshot save(CampaignSession session) throws Exception {
    return session.save(this::write);
  }

  private void write() throws Exception {
    if (initial) throw new IllegalStateException("Initial save is owned by RC10 generation");
    var root = campaign.checkStage();
    try (var files = Files.list(root)) {
      // A mod can write to saves/common between startup and this tick. The launcher
      // initially supplied an empty private directory, and beforeGameSave also checks
      // the actual RC10 slot. A pre-existing campaign slot must never be reused.
      var entries = files.map(p -> p.getFileName().toString()).toList();
      if (entries.stream().anyMatch(name -> name.startsWith("save_")))
        throw new IllegalStateException("Unexpected existing save slot in private stage");
      entries(entries);
    }
    if (!CampaignEngine.hasInstance() || Global.LOADING_SAVE || Global.getCurrentState() != GameState.CAMPAIGN
        || Global.getSettings().isGeneratingNewGame()
        || !(AppDriver.getInstance().getCurrentState() instanceof CampaignState state))
      throw new IllegalStateException("Expected an active campaign");
    var sector = CampaignEngine.getInstance();
    if (Global.getSector() != sector || sector.getCampaignUI() != state)
      throw new IllegalStateException("Mismatched campaign");
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    plugins.add(this);
    try {
      // The RC10 quicksave command calls the manager after a purely visual progress frame.
      String error = CampaignGameManager.o00000(state);
      if (error != null) throw new IllegalStateException("Quicksave failed: " + error);
      verify();
    } finally {
      plugins.remove(this);
    }
  }

  private static CampaignEngine current() {
    if (!CampaignEngine.hasInstance()) throw new IllegalStateException("No campaign engine");
    var engine = CampaignEngine.getInstance();
    if (engine != Global.getSector() || engine != Global.getFactory() || Global.getSettings().isGeneratingNewGame())
      throw new IllegalStateException("Unexpected campaign during reload");
    return engine;
  }

  private static PlayerCampaign player() {
    return PlayerCampaign.of(AppDriver.getInstance().getSession().get("campaign state in session"));
  }

  public static boolean occupied(String candidate) {
    var player = player();
    return player != null && player.occupied(candidate);
  }

  public static void saved(long time, boolean compressed) {
    CampaignGameManager.o00000(time);
    var player = PlayerCampaign.of(AppDriver.getInstance().getCurrentState());
    if (player != null) player.saved(compressed);
  }

  public static boolean compressed(SaveGameData descriptor) {
    boolean zip = descriptor.isCompressed();
    if (CampaignRandom.loading()) CampaignRandom.owner().compressed = zip;
    return zip;
  }

  // Loading from the private title and the live sector share RC10's session key.
  // Leave the enabled list intact and dispatch each mod exactly once.
  public static void onPlayerLoad(ModPlugin plugin, boolean backup, boolean inProgress) {
    if (loading != null) {
      onGameLoad(plugin, false);
      return;
    }
    if (!Global.LOADING_SAVE || !CampaignRandom.loading() || player() == null)
      throw new IllegalStateException("Unexpected player reload dispatch");
    if (inProgress && !NewCampaign.externalSaves())
      throw new IllegalStateException("Incomplete slot has no committed simulation streams");
    // RC10 alone chooses and deserializes a fallback. Only a private replay requires a committed pair.
    CampaignRandom.owner().saveSuffix = backup ? ".bak" : inProgress ? ".inprogress" : "";
    plugin.onGameLoad(false);
  }

  // RC10 dispatches the enabled mods in order. Our own onGameLoad runs last, too late
  // to check the deserialized sector before another plugin has had a chance to edit it.
  public static void onGameLoad(ModPlugin plugin, boolean newGame) {
    var checkpoint = loading;
    if (checkpoint == null) throw new IllegalStateException("Unexpected reload dispatch");
    if (checkpoint.observe || !checkpoint.initial) checkpoint.beforePlugin(newGame);
    checkpoint.trace("beforePlugin");
    plugin.onGameLoad(newGame);
    checkpoint.trace(plugin.getClass().getName());
  }

  private void beforePlugin(boolean newGame) {
    if (newGame || saved == null || !Global.LOADING_SAVE || Global.getCurrentState() != GameState.TITLE)
      throw new IllegalStateException("Unexpected reload dispatch");
    if (verified != null) return;
    var sector = current();
    var start = Start.read(sector);
    saved.check(start);
    if (active != null) active.check(sector);
    verified = sector;
    watch(sector);
    if (observe) report("verified beforePlugins loading=true", start);
  }

  @Override
  public void onGameLoad(boolean newGame) {
    if (++callbacks != 1 || newGame || !Global.LOADING_SAVE || Global.getCurrentState() != GameState.TITLE)
      throw new AssertionError("Unexpected reload callback");
    loaded = current();
    watch(loaded);
  }

  @Override
  public final void onNewGame() {
    throw new AssertionError("Unexpected generation during reload");
  }

  /** Resume through the session boundary and restore its simulation streams only after a fresh claim. */
  public final CampaignSession resume(CampaignSession session) throws Exception {
    if (initial || !reload) throw new IllegalStateException("Checkpoint reload not configured");
    var next = session.reload(this::reopen);
    if (CampaignRandom.active()) CampaignRandom.enterSimulation();
    return next;
  }

  protected void prepare(CampaignState state) throws Exception {
    campaign.prepare(state, CampaignEngine.getInstance());
  }

  private CampaignState reopen() throws Exception {
    // RC10 constructs randomised interval timers before state.init or the load manager run.
    if (CampaignRandom.active()) CampaignRandom.enterCheckpointReload();
    var driver = AppDriver.getInstance();
    @SuppressWarnings("unchecked")
    java.util.Map<Object, Object> session = driver.getSession();
    var state = new CampaignState();
    state.init(session);
    if (session.put("campaign state in session", state) != driver.getCurrentState())
      throw new IllegalStateException("Unexpected campaign state before reload");
    load(state);
    campaign.checkStage();
    prepare(state);
    return state;
  }

  protected final void load(CampaignState state) throws Exception {
    var title = campaign.title;
    if (!reload || title == null || loading != null) throw new IllegalStateException("Reload not configured");
    var slot = save.takeSlot(campaign.checkStage());
    var original = current();
    if (Global.LOADING_SAVE || !slot.getFileName().toString().equals(original.getSaveDirName()))
      throw new IllegalStateException("Not the initial campaign slot");
    var before = Start.read(original);
    if (observe || !initial) {
      if (saved == null || verified != null) throw new IllegalStateException("Missing initial save snapshot");
      saved.check(before);
      if (!initial) active.check(original);
    }
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    plugins.add(this);
    loading = this;
    try {
      if (initial && CampaignRandom.active()) CampaignRandom.enterReload();
      // TitleScreenState stays current through callbacks AND the loader's advance(0).
      // The session's CampaignState is only the loader argument until the manager returns.
      var driver = AppDriver.getInstance();
      if (driver.getSession().get("campaign state in session") != state)
        throw new IllegalStateException("Missing campaign state in session");
      GameResources.activate(title, GameState.TITLE);
      beforeReset();
      CampaignEngine.resetInstance();
      if (CampaignEngine.hasInstance()) throw new IllegalStateException("Campaign reset failed");
      afterReset();
      String error = CampaignGameManager.o00000(slot.toString(), state, state);
      if (error != null || Global.LOADING_SAVE || callbacks != 1 || driver.getCurrentState() != title
          || Global.getCurrentState() != GameState.TITLE)
        throw new IllegalStateException("Incomplete campaign reload, manager result=" + error);
      var engine = current();
      if (engine == original || engine != loaded || engine.getCampaignUI() != state
          || !slot.getFileName().toString().equals(engine.getSaveDirName()))
        throw new IllegalStateException("Unexpected sector or slot after reload");
      afterLoad();
      var start = Start.read(engine);
      trace("returned");
      if (!initial) {
        if (verified != engine) throw new IllegalStateException("Unverified checkpoint");
        active.check(engine);
        var expected = active.expected(before);
        motion(before, expected, active.vx, active.vy);
        before = expected;
      }
      if (observe) {
        if (verified != engine) throw new IllegalStateException("Missing pre-plugin verification");
        before.checkPlayer(start);
        report("observed callbacks=" + callbacks + " loading=false", start);
      } else {
        before.check(start);
        report("verified callbacks=" + callbacks + " loading=false", start);
      }
    } finally {
      loading = null;
      plugins.remove(this);
      saved = null;
      active = null;
      loaded = verified = null;
    }
  }
}
