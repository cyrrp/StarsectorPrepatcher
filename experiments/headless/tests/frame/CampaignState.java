package com.fs.starfarer.campaign;

public final class CampaignState {
  public static long frame;
  public enum o {
    OTHER, RESPAWN
  }
  public o dialogType;
  public CampaignEngine engine;
  public o getDialogType() { return dialogType; }
  public void showShuttleDialog() {
    engine.getPlayerFleet().trace.append('S');
    dialogType = o.RESPAWN;
    engine.setPaused(true);
  }
}
