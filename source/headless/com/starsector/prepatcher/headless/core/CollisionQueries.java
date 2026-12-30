package com.starsector.prepatcher.headless.core;

import java.lang.constant.ClassDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;

/** One RC10 geometry plan, after startup device edits and before Prepatcher. */
public final class CollisionQueries implements ClassFileTransformer {
  private final boolean contours, rays, ai;
  private static volatile CollisionQueries installed;
  private static volatile Thread owner;
  private final Diagnostics diagnostics;
  private static volatile Throwable failure;

  record Diagnostics(boolean verifyContours, boolean verifyRays, ClassDesc comparison) {
  }

  private CollisionQueries(boolean contours, boolean rays, boolean ai, Diagnostics diagnostics) {
    this.contours = contours;
    this.rays = rays;
    this.ai = ai;
    this.diagnostics = diagnostics;
  }

  public static void install(Instrumentation inst, boolean contours, boolean rays, boolean ai) {
    install(inst, contours, rays, ai, null);
  }

  static synchronized void install(Instrumentation inst, boolean contours, boolean rays, boolean ai,
      Diagnostics tests) {
    if (ai && !rays) throw new IllegalArgumentException("AI queries require ray cells");
    if (!contours && !rays) return;
    if (installed != null) throw new IllegalStateException("Collision adapters already installed");
    owner = Thread.currentThread();
    installed = new CollisionQueries(contours, rays, ai, tests);
    inst.addTransformer(installed);
  }

  static Thread owner() {
    return owner;
  }

  // StandaloneBattle serializes missions. The host may run one on a different thread from premain.
  static void mission(Thread thread) {
    var config = installed;
    if (config == null) return;
    if (thread == null && config.rays) RayCells.release();
    owner = thread;
  }

  static Diagnostics diagnostics() {
    return installed.diagnostics;
  }

  static boolean failed() {
    return failure != null;
  }

  static void failed(Throwable error) {
    failure = error;
  }

  /** Class definition can continue after a transformer failure. Also check after lazy combat classes are used. */
  public static void check() {
    if (failure != null) throw new IllegalStateException("Collision adapter unavailable", failure);
  }

  @Override
  public byte[] transform(ClassLoader loader, String name, Class<?> previous, ProtectionDomain domain, byte[] input) {
    if (loader != CollisionQueries.class.getClassLoader()) return null;
    boolean shape = contours && (ContourFilter.TARGET.equals(name) || ContourFilter.MATH.equals(name));
    boolean cells =
        rays && (RayCells.GRID.equals(name) || RayCells.RAYS.equals(name) || ai && (RayCells.DEFENSE.equals(name)
            || RayCells.FIRE.equals(name) || RayCells.PILOT.equals(name) || RayCells.FIGHTER.equals(name)));
    if (!shape && !cells) return null;
    try {
      if (previous != null) throw new IllegalStateException("Late collision transformer");
      byte[] out = shape ? ContourFilter.apply(name, input) : input;
      return cells ? RayCells.apply(loader, name, out, shape) : out;
    } catch (Throwable problem) {
      failed(new IllegalStateException(name, problem));
      return null;
    }
  }
}
