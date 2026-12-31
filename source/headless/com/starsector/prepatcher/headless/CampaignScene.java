package com.starsector.prepatcher.headless;

import static com.starsector.prepatcher.headless.CombatView.*;

import java.util.List;

/** Visible world only. Every list belongs to the same viewport and completed campaign frame. */
public record CampaignScene(int frame, float x, float y, float span, Background sky, List<Warp> warp,
    PlanetScene planets, List<OverlaySprite> objects, List<OverlaySprite> indicators) {
  /** Displacements of the interior of RC10's 16 by 16 hyperspace mesh, with y changing fastest. */
  public record Warp(float dx, float dy) {}

  public CampaignScene {
    objects = List.copyOf(objects);
    indicators = List.copyOf(indicators);
    warp = List.copyOf(warp);
  }
}
