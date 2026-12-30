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

  // Recorded before moving the named generators out of the RC10 harness. Include rejection
  // sampling and gaussian caching. Neither a stream ordinal nor calls to other streams matter.
  private static void named(String name, long key, long first, int bounded, String id, long calls, long digest) {
    var stream = SimulationRandomStream.named(314259195L, name);
    if (stream.calls() != 0 || stream.digest() != key || stream.nextLong() != first)
      throw new AssertionError("initial stream " + name);
    SimulationRandomStream.named(314259195L, "ID").nextGaussian();
    if (stream.nextInt(1_073_741_825) != bounded || !stream.entityId().toString().equals(id))
      throw new AssertionError("draw order " + name);
    stream.nextGaussian();
    stream.nextGaussian();
    if (stream.calls() != calls || stream.digest() != digest) throw new AssertionError("draw trace " + name);
  }

  public static void main(String[] args) {
    named("ENGINE", 0xbf4012be0733ad0fL, 0xb5dcdc24bcccd675L, 837570652, "b6ed4b69-8be5-4fbd-ae65-92b6cac09bb2", 11,
        0x9b113059964cb01dL);
    named("ENGINE_GLOW", 0xbdea31b51848899aL, 0xe33eba4ed1c8229fL, 690320745, "fa400333-e7aa-490a-8683-f6f609c8dca3",
        14, 0x2f912414d45c6509L);
    named("AI.seed", 0xf42a22f2d8487253L, 0x90a21e6a0587eab9L, 42650699, "0133445d-132f-4f60-b5d5-dbde587bffcf", 11,
        0x99573386fd06b4ccL);
    named("⚡/ожидание.世界", 0x2c68faf9dcfe20b1L, 0x5b37db78540f6c26L, 444240163, "8ab1ae21-51de-483c-8c99-945493180d8f",
        13, 0xf79ba93704eea425L);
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
