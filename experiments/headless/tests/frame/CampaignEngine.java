package com.fs.starfarer.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.campaign.fleet.CampaignFleet;

public final class CampaignEngine implements SectorAPI {
  private static CampaignEngine current;
  public boolean paused;
  private final CampaignFleet fleet = new CampaignFleet();
  public CampaignEngine() {
    current = this;
    Global.sector = this;
  }
  public static boolean hasInstance() {
    return current != null;
  }
  public static CampaignEngine getInstance() {
    if (current == null) throw new AssertionError("Reader would allocate a sector after reset");
    return current;
  }
  public static void resetInstance() {
    current = null;
  }
  public CampaignFleet getPlayerFleet() { return fleet; }
  public boolean isPaused() { return paused; }
  public void setPaused(boolean value) {
    paused = value;
    fleet.trace.append(value ? 'P' : 'R');
  }
}
