package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.campaign.CampaignState;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatState;
import com.fs.state.AppDriver;
import java.util.concurrent.Callable;

/** RC10 constructs the combat map inside a dialog action, before the campaign fade finishes. */
final class PlayerCampaign extends CampaignState {
  private CombatRandom streams;
  private CombatEngine combat;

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

  boolean fadingToBattle() {
    return streams != null && !getFader().isIdle();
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
      // The map loader creates the star field from the current logical screen size.
      GameResources.screen(1024, 640);
      InputClock.begin(CombatSession.TICKS_PER_SECOND);
      try {
        return action.call();
      } finally {
        InputClock.end();
        GameResources.screen(1280, 800);
      }
    });
  }
}
