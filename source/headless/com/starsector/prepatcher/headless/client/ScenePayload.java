package com.starsector.prepatcher.headless.client;

import com.starsector.prepatcher.headless.CombatEvent;
import com.starsector.prepatcher.headless.CombatEvent.*;

/** SCENE 1 event fields. The archive worker owns all number formatting and escaping. */
public final class ScenePayload {
  private ScenePayload() {}
  public static String format(CombatEvent event) {
    return switch (event) {
      case Effect e -> effect(e);
      case Debris.Hit h -> "DEBRIS\t" + h.x() + "\t" + h.y() + "\t" + h.vx() + "\t" + h.vy() + "\t" + h.angle() + "\t"
          + h.hpAfter() + "\t" + h.hullDamage();
      case Debris.Burst b -> "BURST\t" + b.x() + "\t" + b.y() + "\t" + b.vx() + "\t" + b.vy() + "\t" + b.size() + "\t"
          + b.count() + "\t" + b.angle() + "\t" + b.spread() + "\t" + b.minSpeed() + "\t" + b.speedRange() + "\t"
          + b.maxSpin() + "\t" + b.rgb();
      case Splinter.Hit h ->
        "SPLINTER\t" + h.x() + "\t" + h.y() + "\t" + h.width() + "\t" + h.height() + "\t" + h.angle() + "\t" + h.ttl();
      case Splinter.Drop d -> "DROP";
      case Magic.Beam b -> "MAGIC\tBEAM\t" + b.duration() + "\t" + b.fade() + "\t" + b.width() + "\t" + b.x() + "\t"
          + b.y() + "\t" + b.angle() + "\t" + b.length() + "\t" + b.coreARGB() + "\t" + b.fringeARGB();
      case Magic.Sprite s -> sprite(s);
      case Arc a ->
        "ARC\t" + a.x() + "\t" + a.y() + "\t" + a.toX() + "\t" + a.toY() + "\t" + a.fringe() + "\t" + a.core() + "\t"
            + a.width() + "\t" + a.segmentLength() + "\t" + a.reduction() + "\t" + a.zigzag() + "\t" + a.flicker();
      case Exhaust.Start s -> "EXHAUST\tSTART\t" + s.emitter() + "\t" + s.argb() + "\t" + s.width() + "\t"
          + s.duration() + "\t" + s.minSeg() + "\t" + s.maxSeg() + "\t" + s.mult() + "\t" + s.mode() + "\t" + s.blend();
      case Exhaust.Point p -> "EXHAUST\tPOINT\t" + p.emitter() + "\t" + p.x() + "\t" + p.y() + "\t" + p.vx() + "\t"
          + p.vy() + "\t" + p.alpha();
      case Exhaust.Break b -> "EXHAUST\tBREAK\t" + b.emitter();
      case Exhaust.Stop s -> "EXHAUST\tSTOP\t" + s.emitter();
    };
  }

  private static String effect(Effect e) {
    String kind = switch (e.kind()) {
      case Effect.TRAIL -> "TRAIL";
      case Effect.JET -> "JET";
      case Effect.IMPACT -> "IMPACT";
      default -> throw new IllegalArgumentException("Unknown combat event");
    };
    return kind + "\t" + e.x() + "\t" + e.y() + "\t" + e.vx() + "\t" + e.vy() + "\t" + e.facing() + "\t" + e.radius()
        + "\t" + e.level() + "\t" + e.heading() + "\t" + e.px() + "\t" + e.py() + "\t" + e.shotVx() + "\t" + e.shotVy()
        + "\t" + e.shotFacing();
  }

  private static String sprite(Magic.Sprite s) {
    var i = s.image();
    var n = s.noise();
    String key = i.texture().replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    return "MAGIC\t" + s.kind() + "\t" + s.layer() + "\t" + s.position() + "\t" + key + "\t" + i.width() + "\t"
        + i.height() + "\t" + i.cx() + "\t" + i.cy() + "\t" + i.angle() + "\t" + i.argb() + "\t" + i.alpha() + "\t"
        + i.src() + "\t" + i.dst() + "\t" + i.u() + "\t" + i.v() + "\t" + i.du() + "\t" + i.dv() + "\t" + s.x() + "\t"
        + s.y() + "\t" + s.vx() + "\t" + s.vy() + "\t" + s.gx() + "\t" + s.gy() + "\t" + s.ax() + "\t" + s.ay() + "\t"
        + s.relativeAngle() + "\t" + s.spin() + "\t" + (s.parent() ? 1 : 0) + "\t" + (s.fadeOnDeath() ? 1 : 0) + "\t"
        + s.fadeIn() + "\t" + s.full() + "\t" + s.fadeOut() + "\t" + s.anchorFacing() + "\t" + n.jitterRange() + "\t"
        + n.jitterTilt() + "\t" + n.jitterX() + "\t" + n.jitterY() + "\t" + n.jitterZ() + "\t" + n.flickerRange() + "\t"
        + n.flickerMedian() + "\t" + (n.hasDelay() ? 1 : 0) + "\t" + n.delayMin() + "\t" + n.delayMax() + "\t"
        + n.delayInterval() + "\t" + n.delayElapsed();
  }
}
