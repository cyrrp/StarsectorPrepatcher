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
final class PlayerCampaign extends CampaignState {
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

  PlayerCampaign(Path saves) {
    this.saves = saves;
  }

  boolean occupied(String candidate) {
    return Files.exists(saves.resolve(candidate), LinkOption.NOFOLLOW_LINKS);
  }

  void saved() {
    var sector = CampaignEngine.getInstance();
    CampaignRandom.SavedStreams.save(saves, sector, start(sector));
  }

  // F9 uses the last manually saved or loaded directory, which can differ from Continue.
  private static final class QuickSlot extends CampaignGameManager {
    static Path selected() { return o00000(true) ? Path.of(Õ00000).toAbsolutePath() : null; }
  }

  @Override
  public void quickLoad() {
    var slot = QuickSlot.selected();
    if (slot == null) {
      super.quickLoad();
      return;
    }
    CampaignRandom.SavedStreams saved;
    try {
      saved = CampaignRandom.SavedStreams.read(saves, slot);
    } catch (CampaignCheckpoint.LoadFailure failure) {
      CampaignEngine.getInstance().setPaused(true);
      showMessageDialog("Error loading saved game:\n" + failure.getMessage());
      return;
    }
    reload(saved, super::quickLoad);
  }

  @Override
  public void dialogDismissed(com.fs.starfarer.ui.oo0OOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO dialog, int result) {
    if (result == 0 && getDialogType() == CampaignState.o.Ô00000 && dialog instanceof LoadGameDialog load
        && load.getSelectedData() != null) {
      CampaignRandom.SavedStreams saved;
      try {
        saved = CampaignRandom.SavedStreams.read(saves, load.getSelectedData().getSaveDir().getAbsoluteFile().toPath());
      } catch (CampaignCheckpoint.LoadFailure failure) {
        super.dialogDismissed(dialog, 1);
        showMessageDialog("Error loading saved game:\n" + failure.getMessage());
        return;
      }
      reload(saved, () -> super.dialogDismissed(dialog, result));
    } else {
      super.dialogDismissed(dialog, result);
    }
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

  @Override
  public void startBattle(BattleCreationContext context) {
    if (streams != null || isTransitioningToNextState() || getCurrentInteractionDialog() == null
        || AppDriver.getInstance().getSession().containsKey(CampaignBattle.RESULT))
      throw new IllegalStateException("Expected an active interaction");
    long seed = Global.getSector().getPlayerBattleSeed();
    try {
      var random = scoped(() -> HeadlessAgent.profile().startRandom(seed), () -> {
        super.startBattle(context);
        return CombatRandom.owner();
      });
      if (!isTransitioningToNextState()) return; // RC10 found no battle creation plugin.
      combat = CombatEngine.getInstance();
      if (!CombatState.STATE_ID.equals(getNextState()) || combat.getContext() != context
          || !CampaignState.STATE_ID.equals(combat.getStateToReturnTo()))
        throw new IllegalStateException("Invalid campaign battle");
      streams = random;
    } catch (Exception e) {
      throw new IllegalStateException("Could not prepare campaign battle", e);
    }
  }

  boolean fading() {
    return (streams != null || TitleScreenState.STATE_ID.equals(getNextState())) && !getFader().isIdle();
  }

  boolean titleReady() {
    return TitleScreenState.STATE_ID.equals(getNextState()) && getFader().isIdle();
  }

  boolean ready() {
    return streams != null && getFader().isIdle();
  }

  void fight(CampaignSession.Flight flight) throws Exception {
    if (AppDriver.getInstance().getCurrentState() != this || CombatEngine.getInstance() != combat)
      throw new IllegalStateException("Campaign or battle changed during transition");
    CampaignBattle.enterCombat(this);
    var random = streams;
    streams = null;
    scoped(() -> CombatRandom.begin(random), () -> {
      new StandaloneEncounter().fly(combat, random.seed, flight);
      return null;
    });
    combat = null;
    CampaignBattle.returnToCampaign(this);
    getFader().fadeIn();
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
