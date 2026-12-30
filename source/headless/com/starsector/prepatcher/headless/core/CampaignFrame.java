package com.starsector.prepatcher.headless.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.campaign.CampaignEngine;
import com.fs.starfarer.campaign.CampaignState;

/** RC10 CampaignState.advance prologue for one unpaused, normal-speed market group. */
final class CampaignFrame {
  private final CampaignEngine engine;
  private long previous = CampaignState.frame;
  private int tick;

  CampaignFrame(CampaignEngine engine) {
    this.engine = engine;
  }

  static boolean current(CampaignEngine expected) {
    // RC10 getInstance() creates and publishes a new sector if resetInstance() cleared it.
    return CampaignEngine.hasInstance() && CampaignEngine.getInstance() == expected && Global.getSector() == expected;
  }

  /**
   * RC10 CampaignState.advance, immediately before reading the UI buttons. Resolve the pending
   * fleet loss at a commit boundary, so taking an extra snapshot can never start a respawn.
   * The original routine selects the respawn plug-in and handles remaining automated ships.
   */
  void resolveFleet(CampaignState state) throws ReflectiveOperationException {
    if (engine.isPaused() && !engine.getPlayerFleet().isValidPlayerFleet() && state.getDialogType() == null)
      engine.setPaused(false);
    if (!engine.isPaused() && !engine.getPlayerFleet().isValidPlayerFleet() && state.getDialogType() == null) {
      var prompt = CampaignState.class.getDeclaredMethod("showShuttleDialog");
      prompt.setAccessible(true);
      prompt.invoke(state);
    }
  }

  float begin(int next, float amount) {
    if (!current(engine) || engine.isPaused())
      throw new IllegalStateException("Frame requires the active unpaused sector");
    if (next != Math.incrementExact(tick) || CampaignState.frame != previous)
      throw new IllegalStateException("Unexpected campaign frame at tick " + next);
    // The desktop driver clamps the step and increments this process-wide field before
    // any engine calls. CampaignEngine.frame is a different, sector-local counter.
    if (amount > 1f / 30f) amount = 1f / 30f;
    previous = ++CampaignState.frame;
    tick = next;
    return amount;
  }
}
