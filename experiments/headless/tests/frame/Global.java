package com.fs.starfarer.api;

import com.fs.starfarer.api.campaign.SectorAPI;

public final class Global {
  public static SectorAPI sector;
  public static SectorAPI getSector() { return sector; }
}
