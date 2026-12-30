package com.starsector.prepatcher.headless;

import java.util.Objects;

/**
 * Immutable inputs to visual effects. Each adapter hands its value directly to the frame.
 * The code selects the existing effect seed domain. Source zero means no registered ship.
 */
public sealed interface CombatEvent {
  int code();
  default int source() {
    return 0;
  }

  record Effect(int kind, int source, float x, float y, float vx, float vy, float facing, float radius, float level,
      float heading, float px, float py, float shotVx, float shotVy, float shotFacing) implements CombatEvent {
    public static final int TRAIL = 1, JET = 2, IMPACT = 3;
    public Effect {
      if (kind < TRAIL || kind > IMPACT) throw new IllegalArgumentException("Unknown combat event");
    }
    public int code() {
      return kind;
    }
  }

  sealed interface Debris extends CombatEvent {
    // The client chooses a 30..60 degree cone and applies the 20/100/200 HP thresholds (up to 1000 damage).
    record Hit(float x, float y, float vx, float vy, float angle, float hpAfter, float hullDamage) implements Debris {
      public int code() {
        return 4;
      }
    }

    // Size is SMALL, MEDIUM or LARGE. Speed is minSpeed + uniform * speedRange. Null RGB means default tint.
    record Burst(float x, float y, float vx, float vy, String size, int count, float angle, float spread,
        float minSpeed, float speedRange, float maxSpin, Integer rgb) implements Debris {
      public Burst {
        Objects.requireNonNull(size);
      }
      public int code() {
        return 5;
      }
    }
  }

  sealed interface Splinter extends CombatEvent {
    // Local to the struck ship. Rotate (x,y) by facing and draw at angle - 90 + facing.
    record Hit(int source, float x, float y, float width, float height, float angle, float ttl) implements Splinter {
      public int code() {
        return 6;
      }
    }
    record Drop(int source) implements Splinter {
      public int code() {
        return 7;
      }
    }
  }

  sealed interface Magic extends CombatEvent {
    String kind();
    default int code() {
      return 8;
    }

    record Beam(float duration, float fade, float width, float x, float y, float angle, float length, int coreARGB,
        int fringeARGB) implements Magic {
      public String kind() {
        return "BEAM";
      }
    }

    record Image(String texture, float width, float height, float cx, float cy, float angle, int argb, float alpha,
        int src, int dst, float u, float v, float du, float dv, int id) {
      public Image(String texture, float width, float height, float cx, float cy, float angle, int argb, float alpha,
          int src, int dst, float u, float v, float du, float dv) {
        this(texture, width, height, cx, cy, angle, argb, alpha, src, dst, u, v, du, dv, 0);
      }

      public Image {
        Objects.requireNonNull(texture);
      }
    }
    record Noise(float jitterRange, float jitterTilt, float jitterX, float jitterY, float jitterZ, float flickerRange,
        float flickerMedian, boolean hasDelay, float delayMin, float delayMax, float delayInterval,
        float delayElapsed) {
    }

    // MagicRender passes cumulative end times. ax,ay are OBJECT offset or SCREEN aspect ratio.
    record Sprite(String kind, int source, String layer, String position, Image image, float x, float y, float vx,
        float vy, float gx, float gy, float ax, float ay, float relativeAngle, float spin, boolean parent,
        boolean fadeOnDeath, float fadeIn, float full, float fadeOut, float anchorFacing, Noise noise)
        implements Magic {
      public Sprite {
        Objects.requireNonNull(kind);
        Objects.requireNonNull(layer);
        Objects.requireNonNull(position);
        Objects.requireNonNull(image);
        Objects.requireNonNull(noise);
      }
    }
  }

  record Arc(float x, float y, float toX, float toY, int fringe, int core, float width, float segmentLength,
      float reduction, float zigzag, float flicker) implements CombatEvent {
    public int code() {
      return 9;
    }
  }

  sealed interface Exhaust extends CombatEvent {
    int emitter();
    default int code() {
      return 10;
    }

    record Start(int emitter, int argb, float width, float duration, float minSeg, float maxSeg, float mult,
        String mode, String blend) implements Exhaust {
      public Start {
        Objects.requireNonNull(mode);
        Objects.requireNonNull(blend);
      }
    }
    /** A recorded point shares its emitter's immutable style even if a reader missed the initial frame. */
    record Point(int emitter, float x, float y, float vx, float vy, float alpha, Start start, int segment)
        implements Exhaust {
      public Point(int emitter, float x, float y, float vx, float vy, float alpha) {
        this(emitter, x, y, vx, vy, alpha, null, 0);
      }

      public Point {
        if (segment < 0 || start != null && start.emitter() != emitter)
          throw new IllegalArgumentException("Invalid exhaust source");
      }
    }
    record Break(int emitter) implements Exhaust {
    }
    record Stop(int emitter) implements Exhaust {
    }
  }
}
