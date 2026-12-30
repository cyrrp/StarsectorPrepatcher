package com.starsector.prepatcher.headless;

import java.util.Arrays;
import java.util.Random;

public final class SeedCheck {
  private static long[] run(long seed, long battle, int frames, boolean reverse) {
    CombatSeeds seeds = new CombatSeeds(seed, battle);
    int n = 64;
    Random[] damage = new Random[n];
    Random[] chance = new Random[n];
    for (int p = 0; p < n; p++) {
      int id = reverse ? n - 1 - p : p;
      chance[id] = seeds.chance(id);
      damage[id] = seeds.damage(id);
    }
    long[] values = new long[n * 512];
    for (int i = 0; i < values.length; i++) {
      int tick = i / n;
      int weapon = reverse ? n - 1 - i % n : i % n;
      if (reverse) {
        chance[weapon].nextDouble();
        if (weapon == 13) chance[weapon].nextGaussian();
      }
      for (int f = 0; f < frames; f++) {
        Random fx = new Random(seeds.effectSeed(tick, weapon, 3, 0));
        for (int j = 0; j <= f; j++) fx.nextDouble();
      }
      values[tick * n + weapon] = damage[weapon].nextLong();
    }
    return values;
  }

  public static void main(String[] args) {
    long[] a = run(42, 77, 0, false);
    if (Arrays.equals(a, run(42, 78, 0, false))) throw new AssertionError("combat id");
    if (Arrays.equals(a, run(43, 77, 0, false))) throw new AssertionError("root seed");
    if (Arrays.equals(a, run(42L + (1L << 48), 77, 0, false))) throw new AssertionError("seed high bits");
    for (int frames : new int[]{0, 1, 17}) {
      if (!Arrays.equals(a, run(42, 77, frames, true))) throw new AssertionError("draw order");
    }
    if (!Arrays.equals(a, run(42, 77, 0, false))) throw new AssertionError("reuse");
    var seeds = new CombatSeeds(42, 77);
    long fx = seeds.effectSeed(1, 2, 3, 4);
    if (fx == seeds.effectSeed(0, 2, 3, 4) || fx == seeds.effectSeed(1, 0, 3, 4) || fx == seeds.effectSeed(1, 2, 0, 4)
        || fx == seeds.effectSeed(1, 2, 3, 0))
      throw new AssertionError("event id");
    String signature = "v%d %016x %016x %016x %016x %08x".formatted(CombatSeeds.VERSION, a[0], a[1],
        seeds.chance(0).nextLong(), fx, Arrays.hashCode(a));
    if (!signature.equals("v1 1507b706f292ce1f dfac465b0af820de 3086b27d4d6b5d98 9622efe14d1eb4aa 7e200e57"))
      throw new AssertionError("sequence changed " + signature);
    System.out.println(signature);
  }
}
