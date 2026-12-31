package com.starsector.prepatcher.headless;

import java.util.List;

/**
 * An immutable combat snapshot. It can be retained across ticks and read without any game classes.
 * Positions, velocities, hit points and flux are in the engine's units. Angles are in degrees.
 * The snapshot is authoritative and can include ships outside a particular player's sensor range.
 */
public record CombatView(int tick, float elapsed, List<Ship> ships, List<Shot> shots, List<Beam> beams) {
  public CombatView {
    ships = List.copyOf(ships);
    shots = List.copyOf(shots);
    beams = List.copyOf(beams);
  }

  /** Optional per-frame artwork. A headless host without a pilot never builds these lists. */
  public record Appearance(List<WeaponSprite> weapons, List<EngineJet> jets, List<Shield> shields,
      List<ShotSprite> shots, List<OverlaySprite> overlays, List<OverlaySprite> terrain, PlanetScene planets) {
    public Appearance(List<WeaponSprite> weapons, List<EngineJet> jets, List<Shield> shields, List<ShotSprite> shots) {
      this(weapons, jets, shields, shots, List.of(), List.of());
    }

    public Appearance(List<WeaponSprite> weapons, List<EngineJet> jets, List<Shield> shields, List<ShotSprite> shots,
        List<OverlaySprite> overlays) {
      this(weapons, jets, shields, shots, overlays, List.of());
    }

    public Appearance(List<WeaponSprite> weapons, List<EngineJet> jets, List<Shield> shields, List<ShotSprite> shots,
        List<OverlaySprite> overlays, List<OverlaySprite> terrain) {
      this(weapons, jets, shields, shots, overlays, terrain, PlanetScene.EMPTY);
    }

    public Appearance {
      weapons = List.copyOf(weapons);
      jets = List.copyOf(jets);
      shields = List.copyOf(shields);
      shots = List.copyOf(shots);
      overlays = List.copyOf(overlays);
      terrain = List.copyOf(terrain);
    }
  }

  /** Planet textures use the same material IDs as the other sampled artwork. */
  public record PlanetMaterial(int id, int argb) {
    public static final PlanetMaterial NONE = new PlanetMaterial(0, 0);
  }

  public record PlanetLight(float x, float y, float z, int argb) {}

  /** A shield's thickness is the fractional increase in sphere radius. */
  public record PlanetShield(PlanetMaterial material, float thickness) {
    public static final PlanetShield NONE = new PlanetShield(PlanetMaterial.NONE, 0);
  }

  /** Radii and atmosphere width include the visual scale. Both angles are sampled at the pose tick. */
  public record PlanetBody(int flags, int detail, float x, float y, float radius, float tilt, float pitch,
      float angle, float cloudAngle, PlanetLight primary, PlanetLight secondary, PlanetMaterial ground,
      PlanetMaterial clouds, PlanetMaterial glow, PlanetMaterial atmosphere, PlanetMaterial halo,
      float atmosphereWidth, float haloRadius, PlanetShield shield, PlanetShield shield2) {
    public static final int BACKGROUND = 1, STAR = 2, ADDITIVE = 4, REVERSE_GLOW = 8,
        ABSOLUTE_LIGHT = 16, SECOND_LIGHT = 32, LIGHT_COLOR = 64;

    public List<PlanetMaterial> materials() {
      return List.of(ground, clouds, glow, atmosphere, halo, shield.material(), shield2.material());
    }
  }

  public record PlanetScene(float mapWidth, float mapHeight, float bgWidth, float bgHeight, List<PlanetBody> bodies) {
    public static final PlanetScene EMPTY = new PlanetScene(0, 0, 0, 0, List.of());
    public PlanetScene { bodies = List.copyOf(bodies); }
  }

  /** One centered sprite in world units for the local camera. */
  public record OverlaySprite(int argb, boolean additive, float x, float y, float angle, Surface surface) {}

  /** Pilot-only shield. World center, angles in degrees, texture and wave phases in radians. */
  public record Shield(int ship, int inner, int line, int innerArgb, int ringArgb, boolean additive, float x,
      float y, float facing, float arc, float radius, float alpha, float spin, float wave, float width,
      float amplitude, float[] opacity) {
    public Shield { opacity = opacity.clone(); }
    @Override public float[] opacity() { return opacity.clone(); }
    public int points() { return opacity.length; }
    public float opacity(int index) { return opacity[index]; }
  }

  /** A burning nozzle in world space. A negative ship means -(1 + index in shots). Flags: 1 below hull, 2 fighter, 4 omega. */
  public record EngineJet(int ship, int slot, int flags, int argb, float x, float y, float angle,
      float width, float length, float power, float spread, float peak, float phase, float bend, float sway,
      float halo, float core, float light, int tint, int strip, int flame, int glow) {}

  /** The initial sprite metadata, even if a mod switches the active texture later. */
  public record Asset(String path, float width, float height, float cx, float cy) {
  }

  /** A null value means capture is off. An empty binding explicitly retires a previous sprite. */
  public record Surface(int id, float width, float height, float cx, float cy, float u, float v, float du, float dv) {
    public static final Surface EMPTY = new Surface(0, 0, 0, 0, 0, 0, 0, 0, 0);
  }

  /** Local mount index, in RC10 draw order. Flags: 1 additive, 2 barrel, 4 decorative, 8 loaded missile,
   * bit 20 weapon damage, bit 21 muzzle glow, bit 22 charge. Bits 4..19 index the tube or effect layer. */
  public record WeaponSprite(int ship, int mount, int flags, int argb, float x, float y, float angle, Surface surface) {}

  /** SHOT binds a sprite to a hull, transient shot or beam. Free particles have no identity. */
  public record ShotSprite(long id, int kind, int argb, float x, float y, float angle, float cycles, float offset,
      Surface surface) {}

  public record Mount(String slot, String weapon, float x, float y, float angle, float charge, float cooldown, int ammo,
      boolean disabled) {
  }

  public record Ship(int id, int owner, String hull, Asset asset, Surface surface, float x, float y, float vx, float vy,
      float facing, float hp, float flux, boolean phased, boolean shieldOn, float shieldFacing, float shieldArc,
      float shieldRadius, List<Mount> mounts) {
    public Ship {
      mounts = List.copyOf(mounts);
    }
  }

  /** Missiles are included once, even when the game exposes them through both collections. */
  public record Shot(long id, boolean missile, int owner, String spec, float x, float y, float vx, float vy,
      float facing) {
  }

  public record Beam(long id, float x, float y, float toX, float toY, float width, float brightness) {
  }

  /** Mission nebula in RC10's column-major order. Both views use the same cell of the 4x4 atlas. */
  public record Cloud(int index, int u, int v, float thickness) {}
  public record Nebula(int texture, int left, int below, int rows, float tileSize, List<Cloud> clouds) {
    public Nebula { clouds = List.copyOf(clouds); }
  }

  /** Pilot-only, once per mission. Sprite positions are in the RC10 background projection. */
  public record Star(int id, int argb, float x, float y, float size, float parallax) {}
  public record Background(int id, int argb, float screenWidth, float screenHeight, float width, float height,
      float offsetX, float offsetY, List<Star> stars) {
    public Background {
      stars = List.copyOf(stars);
    }
  }
}
