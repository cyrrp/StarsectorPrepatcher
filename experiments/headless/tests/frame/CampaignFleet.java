package com.fs.starfarer.campaign.fleet;

public final class CampaignFleet {
  public boolean usable = true;
  public final StringBuilder trace = new StringBuilder();
  public boolean isValidPlayerFleet() {
    trace.append('V');
    return usable;
  }
}
