package com.fs.starfarer.api;

import com.fs.starfarer.campaign.BaseCampaignEntity;
import com.fs.starfarer.campaign.CampaignEngine;
import java.util.BitSet;

/** Scratch shared by the two advanceEvenIfPaused passes of one location invocation. */
public final class StarsectorPrepatcherPointUpdates {
  private static final ThreadLocal<BitSet> SPARE = new ThreadLocal<>();

  private StarsectorPrepatcherPointUpdates() {}

  public static BitSet borrow() {
    BitSet marks = SPARE.get();
    if (marks == null) return new BitSet();
    SPARE.set(null);
    return marks;
  }

  public static void release(BitSet marks) {
    if (marks == null || marks.size() > 65_536) return;
    marks.clear();
    SPARE.set(marks);
  }

  public static boolean skipPausedCallback(BitSet marks, int index, Object entity, Object location) {
    if (marks == null || !marks.get(index)) return false;
    // Earlier callbacks can move a point, replace the current location or pause the game.
    if (((BaseCampaignEntity) entity).getContainingLocation() != location || !CampaignEngine.hasInstance())
      return false;
    var engine = CampaignEngine.getInstance();
    return Global.getSector() == engine && engine.getClass() == CampaignEngine.class
        && engine.getCurrentLocation() == location && !engine.isPaused();
  }
}
