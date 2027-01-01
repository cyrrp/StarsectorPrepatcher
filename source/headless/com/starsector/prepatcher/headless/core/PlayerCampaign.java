package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.campaign.save.CampaignGameManager;
import com.fs.starfarer.campaign.save.LoadGameDialog;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.starfarer.title.TitleScreenState;
import com.fs.state.AppDriver;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.concurrent.Callable;

/** RC10 constructs the combat map inside a dialog action, before the campaign fade finishes. */
public final class PlayerCampaign {
  private static PlayerCampaign current;
  private final CampaignState state;
  private final Path saves;
  private CampaignEngine loaded;
  private CombatRandom streams;
  private CombatEngine combat;

  private Long start;

  long start(CampaignEngine sector) {
    if (start == null) start = sector.getClock().getTimestamp();
    return start;
  }

  void restore(CampaignRandom.SavedStreams saved, CampaignEngine sector) {
    start = saved.restore(sector);
  }

  private PlayerCampaign(CampaignState state, Path saves) {
    this.state = state;
    this.saves = saves;
  }

  static void attach(CampaignState state, Path saves) {
    ScreenActions.CAMPAIGN.require(state.getClass());
    if (current != null) throw new IllegalStateException("Campaign owner already active");
    current = new PlayerCampaign(state, saves);
  }

  static void release() {
    current = null;
  }

  static PlayerCampaign of(Object state) {
    return current != null && current.state == state ? current : null;
  }

  boolean occupied(String candidate) {
    return Files.exists(saves.resolve(candidate), LinkOption.NOFOLLOW_LINKS);
  }

  void saved() {
    var sector = CampaignEngine.getInstance();
    CampaignRandom.SavedStreams.save(saves, sector, start(sector));
  }

  // F9 uses the last manually saved or loaded directory, which can differ from Continue.
  private static Path quickSlot() {
    if (!CampaignGameManager.o00000(true)) return null;
    try {
      var slot = CampaignGameManager.class.getDeclaredField("Õ00000");
      slot.setAccessible(true);
      return Path.of((String) slot.get(null)).toAbsolutePath();
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException("Missing RC10 quick slot", e);
    }
  }

  // Re-enter the original handler inside the loader's random scope exactly once.
  public static boolean quickLoad(CampaignState state) {
    var player = of(state);
    if (player == null || CampaignRandom.loading()) return false;
    var slot = quickSlot();
    if (slot == null) return false;
    player.load(slot, state::quickLoad, () -> CampaignEngine.getInstance().setPaused(true));
    return true;
  }

  public static boolean dialogDismissed(CampaignState state, Object dialog, int result) {
    var player = of(state);
    if (player == null || result != 0 || CampaignRandom.loading() || state.getDialogType() != CampaignState.o.Ô00000
        || !(dialog instanceof LoadGameDialog load) || load.getSelectedData() == null) return false;
    player.load(load.getSelectedData().getSaveDir().getAbsoluteFile().toPath(),
        () -> state.dialogDismissed(load, result), () -> state.dialogDismissed(load, 1));
    return true;
  }

  private void load(Path slot, Runnable action, Runnable cancel) {
    CampaignRandom.SavedStreams saved;
    try {
      saved = CampaignRandom.SavedStreams.read(saves, slot);
    } catch (CampaignCheckpoint.LoadFailure failure) {
      cancel.run();
      state.showMessageDialog("Error loading saved game:\n" + failure.getMessage());
      return;
    }
    reload(saved, action);
  }

  private void reload(CampaignRandom.SavedStreams selection, Runnable action) {
    var previous = CampaignEngine.getInstance();
    CampaignRandom.reload(selection.seed(), () -> {
      action.run();
      var next = CampaignEngine.getInstance();
      if (next == previous) return false;
      restore(selection, next);
      loaded = next;
      return true;
    });
  }

  CampaignEngine takeLoadedSector() {
    var next = loaded;
    loaded = null;
    return next;
  }

  public static boolean startBattle(CampaignState state, BattleCreationContext context) {
    var player = of(state);
    if (player == null || CombatRandom.local() != null) return false;
    player.begin(context);
    return true;
  }

  private void begin(BattleCreationContext context) {
    if (streams != null || state.isTransitioningToNextState() || state.getCurrentInteractionDialog() == null
        || AppDriver.getInstance().getSession().containsKey(CampaignBattle.RESULT))
      throw new IllegalStateException("Expected an active interaction");
    long seed = Global.getSector().getPlayerBattleSeed();
    try {
      var random = scoped(() -> HeadlessAgent.profile().startRandom(seed), () -> {
        state.startBattle(context);
        return CombatRandom.owner();
      });
      if (!state.isTransitioningToNextState()) return; // RC10 found no battle creation plugin.
      combat = CombatEngine.getInstance();
      if (!CombatState.STATE_ID.equals(state.getNextState()) || combat.getContext() != context
          || !CampaignState.STATE_ID.equals(combat.getStateToReturnTo()))
        throw new IllegalStateException("Invalid campaign battle");
      streams = random;
    } catch (Exception e) {
      throw new IllegalStateException("Could not prepare campaign battle", e);
    }
  }

  boolean fading() {
    return (streams != null || TitleScreenState.STATE_ID.equals(state.getNextState())) && !state.getFader().isIdle();
  }

  boolean titleReady() {
    return TitleScreenState.STATE_ID.equals(state.getNextState()) && state.getFader().isIdle();
  }

  boolean ready() {
    return streams != null && state.getFader().isIdle();
  }

  void fight(CampaignSession.Flight flight) throws Exception {
    if (AppDriver.getInstance().getCurrentState() != state || CombatEngine.getInstance() != combat)
      throw new IllegalStateException("Campaign or battle changed during transition");
    CampaignBattle.enterCombat(state);
    var random = streams;
    streams = null;
    scoped(() -> CombatRandom.begin(random), () -> {
      new StandaloneEncounter().fly(combat, random.seed, flight);
      return null;
    });
    combat = null;
    CampaignBattle.returnToCampaign(state);
    state.getFader().fadeIn();
  }

  // Retain the exact combat streams between map creation and deployment, but let the
  // intervening paused campaign frames run with their own clock and random streams.
  private static <T> T scoped(Runnable start, Callable<T> action) throws Exception {
    return StandaloneEncounter.combat(start, () -> {
      // Old journals used separate map and combat screens. A live window keeps its size.
      if (!GameResources.hasWindowSize()) GameResources.screen(1024, 640);
      InputClock.begin(CombatSession.TICKS_PER_SECOND);
      try {
        return action.call();
      } finally {
        InputClock.end();
        if (!GameResources.hasWindowSize()) GameResources.screen(1280, 800);
      }
    });
  }
}
