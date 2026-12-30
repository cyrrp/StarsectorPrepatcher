import com.starsector.prepatcher.headless.core.GameResources;
import com.starsector.prepatcher.headless.core.CampaignRoster;
import com.starsector.prepatcher.headless.core.CampaignView;
import com.fs.starfarer.api.BaseModPlugin;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.fleet.FleetData;
import com.fs.starfarer.campaign.fleet.CampaignFleet;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.launcher.ModManager;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import java.util.List;

/** Reopen only the verified slot created in this process, before claiming the new sector. */
final class CampaignReload extends BaseModPlugin {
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
      var data = (FleetData) fleet.getFleetData();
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

  record Start(List<Member> ships, String location, float x, float y, long timestamp, float credits, int systems,
      int markets) {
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

    void report(String stage) {
      System.out.printf("[Campaign] reload %s systems=%d markets=%d ships=%d timestamp=%d credits=%08x x=%08x y=%08x%n",
          stage, systems, markets, ships.size(), timestamp, Float.floatToRawIntBits(credits),
          Float.floatToRawIntBits(x), Float.floatToRawIntBits(y));
    }
  }

  private int callbacks;
  private CampaignEngine loaded;
  private static Start previous;
  private static Start saved;
  private static Active active;
  private static CampaignEngine verified;

  static void trace(String stage) {
    if (!CampaignGenerators.RELOAD) return;
    boolean capture =
        (CampaignGenerators.OBSERVE_RELOAD || CampaignGenerators.SAVE_AT > 0) && stage.equals("beforeGameSave");
    boolean detail = Boolean.getBoolean("traceCallers");
    if (!capture && !detail) return;
    var next = Start.read(Global.getSector());
    if (capture) {
      saved = next;
      if (CampaignGenerators.SAVE_AT > 0) active = Active.read(Global.getSector());
    }
    if (!detail) return;
    if (!next.equals(previous) || stage.equals("afterGameSave") || stage.equals("returned")) {
      System.out.printf("[Reload] at=%s credits=%.2f systems=%d markets=%d ships=%d location=%s t=%d x=%08x y=%08x%n",
          stage, next.credits, next.systems, next.markets, next.ships.size(), next.location, next.timestamp,
          Float.floatToRawIntBits(next.x), Float.floatToRawIntBits(next.y));
    }
    previous = next;
  }

  private static CampaignEngine current() {
    if (!CampaignEngine.hasInstance()) throw new IllegalStateException("No campaign engine");
    var engine = CampaignEngine.getInstance();
    if (engine != Global.getSector() || engine != Global.getFactory() || Global.getSettings().isGeneratingNewGame())
      throw new IllegalStateException("Unexpected campaign during reload");
    return engine;
  }

  // RC10 dispatches the enabled mods in order. Our own onGameLoad runs last, too late
  // to check the deserialized sector before another plugin has had a chance to edit it.
  static void beforePlugin(boolean newGame) {
    if (newGame || saved == null || !Global.LOADING_SAVE || Global.getCurrentState() != GameState.TITLE)
      throw new IllegalStateException("Unexpected reload dispatch");
    if (verified != null) return;
    var sector = current();
    var start = Start.read(sector);
    saved.check(start);
    if (active != null) active.check(sector);
    verified = sector;
    CampaignChanges.watch(sector);
    if (CampaignGenerators.OBSERVE_RELOAD) start.report("verified beforePlugins loading=true");
  }

  @Override
  public void onGameLoad(boolean newGame) {
    if (++callbacks != 1 || newGame || !Global.LOADING_SAVE || Global.getCurrentState() != GameState.TITLE)
      throw new AssertionError("Unexpected reload callback");
    loaded = current();
    CampaignChanges.watch(loaded);
    CampaignWorldIds.setup("zero");
    System.out.println("[Campaign] reload onGameLoad newGame=false loading=true");
  }

  @Override
  public void onNewGame() {
    throw new AssertionError("Unexpected generation during reload");
  }
  @Override
  public void beforeGameSave() {
    throw new AssertionError("Unexpected save during reload");
  }

  static void load(CampaignSave save, CampaignState state, TitleScreenState title) throws Exception {
    var slot = save.takeSlot(CampaignSetup.checkStage());
    var original = current();
    if (Global.LOADING_SAVE || !slot.getFileName().toString().equals(original.getSaveDirName()))
      throw new IllegalStateException("Not the initial campaign slot");
    var before = Start.read(original);
    if (CampaignGenerators.OBSERVE_RELOAD || CampaignGenerators.SAVE_AT > 0) {
      if (saved == null || verified != null) throw new IllegalStateException("Missing initial save snapshot");
      saved.check(before);
      if (CampaignGenerators.SAVE_AT > 0) active.check(original);
    }
    var plugins = ModManager.getInstance().getEnabledModPlugins();
    var observer = new CampaignReload();
    plugins.add(observer);
    try {
      if (CampaignRandom.active()) {
        if (CampaignGenerators.SAVE_AT > 0) CampaignRandom.enterCheckpointReload();
        else CampaignRandom.enterReload();
      }
      // TitleScreenState stays current through callbacks AND the loader's advance(0).
      // The session's CampaignState is only the loader argument until the manager returns.
      var driver = AppDriver.getInstance();
      if (driver.getSession().get("campaign state in session") != state)
        throw new IllegalStateException("Missing campaign state in session");
      GameResources.activate(title, GameState.TITLE);
      OrbitPlacement.Tracker.beforeReload();
      CampaignEngine.resetInstance();
      if (CampaignEngine.hasInstance()) throw new IllegalStateException("Campaign reset failed");
      System.out.println("[Campaign] reload reset hasInstance=false");
      CampaignWorldIds.setup("reload");
      String error = CampaignGameManager.o00000(slot.toString(), state, state);
      if (error != null || Global.LOADING_SAVE || observer.callbacks != 1 || driver.getCurrentState() != title
          || Global.getCurrentState() != GameState.TITLE)
        throw new IllegalStateException("Incomplete campaign reload, manager result=" + error);
      var engine = current();
      if (engine == original || engine != observer.loaded || engine.getCampaignUI() != state
          || !slot.getFileName().toString().equals(engine.getSaveDirName()))
        throw new IllegalStateException("Unexpected sector or slot after reload");
      OrbitPlacement.Tracker.afterReload();
      var start = Start.read(engine);
      trace("returned");
      if (CampaignGenerators.SAVE_AT > 0) {
        if (verified != engine) throw new IllegalStateException("Unverified checkpoint");
        active.check(engine);
        var expected = active.expected(before);
        System.out.printf("[ResumeMotion] before=%08x,%08x velocity=%08x,%08x module=%08x,%08x%n",
            Float.floatToRawIntBits(before.x), Float.floatToRawIntBits(before.y), Float.floatToRawIntBits(active.vx),
            Float.floatToRawIntBits(active.vy), Float.floatToRawIntBits(expected.x),
            Float.floatToRawIntBits(expected.y));
        before = expected;
      }
      if (CampaignGenerators.OBSERVE_RELOAD) {
        if (verified != engine) throw new IllegalStateException("Missing pre-plugin verification");
        before.checkPlayer(start);
        start.report("observed callbacks=" + observer.callbacks + " loading=false");
      } else {
        before.check(start);
        start.report("verified callbacks=" + observer.callbacks + " loading=false");
      }
    } finally {
      plugins.remove(observer);
      saved = null;
      active = null;
      verified = null;
    }
  }
}
