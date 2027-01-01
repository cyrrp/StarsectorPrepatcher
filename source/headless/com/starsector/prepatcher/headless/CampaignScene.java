package com.starsector.prepatcher.headless;

import static com.starsector.prepatcher.headless.CombatView.*;

import java.util.List;

/** Visible world only. Every list belongs to the same viewport and completed campaign frame. */
public record CampaignScene(int frame, float x, float y, float span, Background sky, List<Warp> warp,
    PlanetScene planets, List<OverlaySprite> objects, List<Jump> jumps, List<Detail> details) {
  /** Displacements of the interior of RC10's 16 by 16 hyperspace mesh, with y changing fastest. */
  public record Warp(float dx, float dy) {}

  /** Insert the masked backdrop and local planet before first, then the strips before bandsAt. */
  public record Jump(int first, int bandsAt, float x, float y, float scale, OverlaySprite mask,
      OverlaySprite destination, PlanetBody icon, float iconAlpha, List<Band> bands) {
    public Jump { bands = List.copyOf(bands); }
  }

  /** Extra draws immediately after the indicated number of world sprites. */
  public sealed interface Detail permits Shadow, Brackets, Ring, PlanetLayer, Strip, Stroke, Mesh, IndicatorLayer { int after(); }
  public enum Factor { ZERO, ONE, SRC_COLOR, INV_SRC_COLOR, SRC_ALPHA, INV_SRC_ALPHA, DST_ALPHA, INV_DST_ALPHA,
    DST_COLOR, INV_DST_COLOR, SRC_ALPHA_SATURATE }
  public enum Equation { ADD, SUBTRACT, REVERSE_SUBTRACT, MIN, MAX }
  public record Blend(int channels, Factor src, Factor dst, Factor srcAlpha, Factor dstAlpha,
      Equation color, Equation alpha) {}
  public enum Topology { QUADS, STRIP, TRIANGLES }
  public record Vertex(float x, float y, float u, float v, int argb) {}
  public record Mesh(int after, int id, Blend blend, Topology topology, List<Vertex> vertices) implements Detail {
    public Mesh { vertices = List.copyOf(vertices); }
  }

  public record Shadow(int after, OverlaySprite mask) implements Detail {}
  public record Brackets(int after, float x, float y, float size, int argb, int glow) implements Detail {}
  public record Ring(int after, float x, float y, Band band) implements Detail {}
  public record PlanetLayer(int after) implements Detail {}

  public record IndicatorLayer(int after) implements Detail {}
  public record Stroke(int after, float width, Blend blend, List<Segment> lines) implements Detail {
    public Stroke { lines = List.copyOf(lines); }
  }
  public record Segment(float x1, float y1, float x2, float y2, int argb, int endArgb) {}

  /** A sampled additive quad strip, sharing one color per inner and outer vertex pair. */
  public record Strip(int after, int id, float u0, float u1, float v, float dv, List<Section> sections) implements Detail {
    public Strip { sections = List.copyOf(sections); }
  }
  public record Section(float innerX, float innerY, float outerX, float outerY, int argb) {}

  /** Static rings use count segments without radial displacements. Dynamic bands have one per segment. */
  public record Band(int id, int argb, boolean additive, float radius, float width, float angle,
      float u0, float u1, float dv, int count, float[] offsets) {
    public Band { offsets = offsets.clone(); }
    public float offset(int index) { return offsets[index]; }
    @Override public float[] offsets() { return offsets.clone(); }
  }

  public CampaignScene {
    jumps = List.copyOf(jumps);
    details = List.copyOf(details);
    objects = List.copyOf(objects);
    warp = List.copyOf(warp);
  }
}
