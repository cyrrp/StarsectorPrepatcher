package com.starsector.prepatcher.headless;

import java.util.Random;
import java.util.UUID;

/**
 * Seed selection and draw accounting shared by combat and campaign. Bind by a stable name
 * once. Count requests for bits, including bounded integer retries. No allocation per draw.
 * A stream and its counters belong to one simulation thread. The digest covers consumed
 * random bits only. It cannot restore a session or prove the rest of the world identical.
 */
@SuppressWarnings("serial")
public final class SimulationRandomStream extends Random {
  private long digest;
  private long calls;

  public long digest() {
    return digest;
  }

  public long calls() {
    return calls;
  }

  public static SimulationRandomStream named(long seed, String name) {
    long key = seed;
    for (int i = 0; i < name.length(); i++) key = mix(key + name.charAt(i));
    return new SimulationRandomStream(key);
  }

  private SimulationRandomStream(long key) {
    super(key);
    digest = key;
  }

  public static long mix(long x) {
    x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
    x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
    return x ^ (x >>> 31);
  }

  @Override
  protected int next(int bits) {
    int value = super.next(bits);
    digest = Long.rotateLeft(digest, 19) * 0x9e3779b97f4a7c15L + ((long) bits << 32) + Integer.toUnsignedLong(value);
    calls++;
    return value;
  }

  // Only Misc.genUID's in-game entity identifiers.
  public UUID entityId() {
    return new UUID((nextLong() & ~0xf000L) | 0x4000L, (nextLong() & (Long.MAX_VALUE >>> 1)) | Long.MIN_VALUE);
  }
}
