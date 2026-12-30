package com.starsector.prepatcher.headless;

import java.util.Random;

/**
 * Experiment 1. The owner of a battle allocates stable simulation ids.
 * Bind a new gameplay stream once, when a weapon is created. Keep it with the weapon.
 * A client can derive an effect seed from a published event in any order.
 */
public final class CombatSeeds {
  public static final int VERSION = 1;
  private static final long DAMAGE = 0x44414d414745L;
  private static final long CHANCE = 0x4348414e4345L;
  private static final long EFFECT = 0x454646454354L;
  private final long combat;

  public CombatSeeds(long worldSeed, long combatId) {
    combat = mix(mix(worldSeed) + combatId);
  }

  /** Also usable to initialize an existing engine or library generator in a compatibility test. */
  public long damageSeed(long weaponId) {
    return mix(mix(combat + DAMAGE) + weaponId);
  }

  public Random damage(long weaponId) {
    return new Random(damageSeed(weaponId));
  }

  public Random chance(long weaponId) {
    return new Random(mix(mix(combat + CHANCE) + weaponId));
  }

  /** occurrence is local to the same tick, source and kind. It never counts frames. */
  public long effectSeed(long tick, long sourceId, int kind, int occurrence) {
    long source = mix(mix(mix(combat + EFFECT) + tick) + sourceId);
    return mix(source + ((long) kind << 32) + Integer.toUnsignedLong(occurrence));
  }

  // Stafford variant 13, as used in SplittableRandom. Only runs at binding or event expansion.
  private static long mix(long x) {
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
    return x ^ (x >>> 31);
  }
}
